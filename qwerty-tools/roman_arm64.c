// SPDX-License-Identifier: GPL-3.0-or-later
// Optional arm64 acceleration of the PQR2 forward pass. Same ordered float
// sums as RomanNet, no word strings, callbacks, files, persistent scratch or I/O.
#include <jni.h>
#include <arm_neon.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

enum { EMBED=32, MAX_WIDTH=768, DEPTH=9, OUTPUT=54, MAX_STEPS=34 };

// The JNI count, element offsets and Java direct buffer size fit signed ints.
#define WEIGHT_COUNT(w) ((5*EMBED+1)*(w)+(DEPTH-1)*(3*(w)+1)*(w)+((w)+1)*OUTPUT)
_Static_assert(WEIGHT_COUNT((size_t)MAX_WIDTH)*sizeof(float)<=INT_MAX, "weights too large");
_Static_assert(3u*(MAX_STEPS+4)*MAX_WIDTH*sizeof(float)<=INT_MAX, "scratch too large");

static inline float32x4_t add4(float32x4_t v, const float *a, const float *b,
                                const float *c, const float *d,
                                float x, float y, float z, float w) {
    v = vaddq_f32(v,vmulq_n_f32(vld1q_f32(a),x));
    v = vaddq_f32(v,vmulq_n_f32(vld1q_f32(b),y));
    v = vaddq_f32(v,vmulq_n_f32(vld1q_f32(c),z));
    return vaddq_f32(v,vmulq_n_f32(vld1q_f32(d),w));
}

static inline void layer_row(float *restrict dst, const float *restrict prev,
        const float *restrict weights, const float *restrict bias,
        int cols, int out, int residual, int last) {
    float row[MAX_WIDTH];
    memcpy(row,bias,(size_t)out*sizeof(float));
    int pending[4],count=0;
    for(int j=0;j<cols;j++) {
        if(prev[j]==0.0f) continue;
        pending[count++]=j;
        if (count!=4) continue;
        int p=pending[0],q=pending[1],r=pending[2],s=pending[3];
        const float *a=weights+p*out, *b=weights+q*out, *c=weights+r*out, *d=weights+s*out;
        float x=prev[p],y=prev[q],z=prev[r],w=prev[s];
        int k=0;
        for(;k+8<=out;k+=8) {
            float32x4_t lo=add4(vld1q_f32(row+k),a+k,b+k,c+k,d+k,x,y,z,w);
            float32x4_t hi=add4(vld1q_f32(row+k+4),a+k+4,b+k+4,c+k+4,d+k+4,x,y,z,w);
            vst1q_f32(row+k,lo);
            vst1q_f32(row+k+4,hi);
        }
        for(;k<out;k++) row[k]=row[k]+x*a[k]+y*b[k]+z*c[k]+w*d[k];
        count=0;
    }
    for(int j=0;j<count;j++) {
        int p=pending[j];
        float x=prev[p];
        const float *a=weights+p*out;
        for(int k=0;k<out;k++) row[k]+=x*a[k];
    }
    if(last) memcpy(dst,row,(size_t)out*sizeof(float));
    else for(int k=0;k<out;k++) {
        float v=row[k]+(residual?dst[k]:0.0f);
        dst[k]=v<0.0f?0.0f:v;
    }
}

// The wider layer exceeds cache on long inputs. Reuse a row of weights
// across all positions before reading the next row. For each output, j
// still increases in the same order as the Java and the short-row kernels.
static inline void large_layer(float *restrict dst, const float *restrict x,
        const float *restrict weights, const float *restrict bias,float *restrict tmp,
        int cols, int out, int step, int n, int residual) {
    float *rows=residual?tmp:dst;
    for(int i=0;i<n;i++) memcpy(rows+i*out,bias,(size_t)out*sizeof(float));
    for(int j=0;j<cols;j++) {
        const float *w=weights+j*out;
        for(int i=0;i<n;i++) {
            float f=x[i*step+j];
            if(f==0.0f) continue;
            float *p=rows+i*out;
            for(int k=0;k<out;k++) p[k]+=w[k]*f;
        }
    }
    if(residual) {
        for(int k=0;k<n*out;k++) {
            float value=tmp[k]+dst[k];
            dst[k]=value<0.0f ? 0.0f:value;
        }
    } else for(int k=0;k<n*out;k++) if(dst[k]<0.0f) dst[k]=0.0f;
}

JNIEXPORT jboolean JNICALL
Java_dev_mozkey_bridge_RomanNet_inferArm64(JNIEnv *env, jclass cls, jobject blocks,
        jfloatArray embedded, jfloatArray result, jint n, jint width) {
    (void)cls;
    if(!blocks || !embedded || !result || n<2 || n>MAX_STEPS ||
       width<96 || width>MAX_WIDTH || width%32!=0) return JNI_FALSE;
    int count=WEIGHT_COUNT(width);
    if((*env)->GetDirectBufferCapacity(env,blocks)!=(jlong)((size_t)count*sizeof(float)) ||
       (*env)->GetArrayLength(env,embedded)!=(n+4)*EMBED ||
       (*env)->GetArrayLength(env,result)!=n*OUTPUT ||
       (*env)->IsSameObject(env,embedded,result)) return JNI_FALSE;
    const float *weights=(*env)->GetDirectBufferAddress(env,blocks);
    if(!weights || ((uintptr_t)weights%_Alignof(float))) return JNI_FALSE;
    const int stride=(n+4)*width;
    float *scratch=calloc((width>=256?3u:2u)*(size_t)stride,sizeof(float));
    if(!scratch) return JNI_FALSE;
    float *input=scratch,*output=input+stride;
    (*env)->GetFloatArrayRegion(env,embedded,0,(n+4)*EMBED,input);
    if((*env)->ExceptionCheck(env)) {
        free(scratch);
        return JNI_FALSE;
    }
    for(int l=0;l<=DEPTH;l++) {
        const int in=l==0?EMBED:width,out=l==DEPTH?OUTPUT:width;
        const int kernel=l==0?5:l==DEPTH?1:3,cols=kernel*in;
        const int skip=l>0 && (l&1)==0;
        const float *bias=weights+cols*out;
        if(l==1) memset(output,0,(size_t)stride*sizeof(float));
        if(l<DEPTH && width>=256) {
            large_layer(output+2*out,input+(2-kernel/2)*in,weights,bias,scratch+2*stride,
                    cols,out,in,n,skip);
        } else for(int i=0;i<n;i++) {
            float *dst=output+(l==DEPTH?i:i+2)*out;
            const float *prev=input+(i+2-kernel/2)*in;
            layer_row(dst,prev,weights,bias,cols,out,skip,l==DEPTH);
        }
        weights=bias+out;
        float *tmp=input; input=output; output=tmp;
    }
    (*env)->SetFloatArrayRegion(env,result,0,n*OUTPUT,input);
    free(scratch);
    return (*env)->ExceptionCheck(env)?JNI_FALSE:JNI_TRUE;
}
