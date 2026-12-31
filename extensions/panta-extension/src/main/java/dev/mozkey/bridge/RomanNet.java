// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Residual edit CNN. The GPU trainer folds inference batch normalization into
 * int8 kernels. A pair of temporal layers adds its input back before the ReLU.
 * The two heads predict a replacement/deletion and one preceding missing key.
 * Scratch arrays never leave the call and contain no persistent key history.
 */
final class RomanNet {
    static final int EMPTY=26, OUTPUT=54, LIMIT=32;
    static final long MAX_BYTES=1_000_000_000L;
    static final long BUILT_IN_BYTES=RomanWeights.BYTES+(long)RomanLiteWeights.BYTES+
            RomanLargeWeights.BYTES+ReadingData.BYTES+PathData.BYTES+RomanRankWeights.BYTES+RomanWideWeights.BYTES+
            RomanJointWeights.BYTES+RomanReserveWeights.BYTES+GlideRankWeights.BYTES+
            NumberRankWeights.BYTES+RivalRankWeights.BYTES+
            BriefData.BYTES+BriefRankWeights.BYTES+OmissionWeights.BYTES;
    static final String ALPHABET="abcdefghijklmnopqrstuvwxyz1234567890";
    // Match the native shape limit. At width 768 the largest PQR2 payload
    // is 14,377,268 bytes and the packed floats occupy 57,308,376 bytes.
    private static final int DEPTH=9, BEAM=20, MAX_WIDTH=768;
    private final int width, depth, embed;
    final boolean lite;
    private final float[] embedding;
    private final float[][] weights=new float[DEPTH+1][], bias=new float[DEPTH+1][];

    // Read-only model coefficients only. On Android with the optional
    // kernel we keep a single direct copy in place of the Java matrices.
    private volatile ByteBuffer blocks;

    // Check after evaluation as a rejected JNI call switches to Java.
    boolean usesArm64() { return blocks!=null; }
    private static final class Arm {
        static final boolean available=load();
        private static boolean load() {
            if (!"Dalvik".equals(System.getProperty("java.vm.name"))) return false;
            try {
                System.loadLibrary("panta_roman");
                return true;
            } catch (LinkageError | SecurityException unsupported) { return false; }
        }
    }
    private static native boolean inferArm64(ByteBuffer weights,float[] features,
                                            float[] logits,int n,int width);

    RomanNet(byte[] bytes) {
        if (bytes.length<8 || bytes.length>MAX_BYTES || BUILT_IN_BYTES>MAX_BYTES) throw new IllegalArgumentException("Model budget");
        ByteBuffer a=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (a.get()!='P' || a.get()!='Q' || a.get()!='R')
            throw new IllegalArgumentException("Unexpected model");
        int format=a.get();
        lite=format=='1';
        width=lite ? 56 : a.getShort();
        depth=lite ? 4 : a.getShort();
        embed=lite ? 20 : 32;
        if (!lite && (format!='2' || width<96 || width>MAX_WIDTH || width%32!=0 || depth!=DEPTH))
            throw new IllegalArgumentException("Unsupported architecture");
        int expected=a.position()+39*(embed+4)+width*(5*embed+8)+(depth-1)*width*(3*width+8)+OUTPUT*(width+8);
        if (bytes.length!=expected) throw new IllegalArgumentException("Model length");
        embedding=matrix(a,39,embed,false);
        ByteBuffer packed=null;
        if (!lite && Arm.available) {
            int total=(5*embed+1)*width+(depth-1)*(3*width+1)*width+(width+1)*OUTPUT;
            try {
                packed=ByteBuffer.allocateDirect(4*total).order(ByteOrder.nativeOrder());
            } catch (OutOfMemoryError noDirectBuffer) { /* use the regular Java path */ }
        }
        java.nio.FloatBuffer values=packed==null ? null : packed.asFloatBuffer();
        for (int i=0; i<=depth; i++) {
            int out=i==depth ? OUTPUT : width;
            float[] w=matrix(a,out,i==0 ? 5*embed : i==depth ? width : 3*width,true);
            bias[i]=new float[out];
            for (int j=0; j<out; j++) bias[i][j]=a.getFloat();
            if (values==null) weights[i]=w;
            else values.put(w).put(bias[i]);
        }
        if (packed!=null) blocks=packed.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }

    // A missing JNI entry or a rejected shape falls back without disabling
    // suggestions or looking at a second editor. Publish only after all rows
    // are ready. A concurrent call may finish with its original buffer.
    private synchronized void useJava() {
        if (blocks==null) return;
        java.nio.FloatBuffer values=blocks.asFloatBuffer();
        for(int i=0;i<=depth;i++) {
            int out=i==depth ? OUTPUT : width;
            weights[i]=new float[out*(i==0 ? 5*embed : i==depth ? width : 3*width)];
            values.get(weights[i]);
            values.position(values.position()+out);
        }
        blocks=null;
    }

    // Input-major layout avoids multiply-adds for zero activations on Android.
    private static float[] matrix(ByteBuffer a,int rows,int cols,boolean transpose) {
        float[] scale=new float[rows], result=new float[rows*cols];
        for(int i=0;i<rows;i++) scale[i]=a.getFloat();
        for(int i=0;i<rows;i++) for(int j=0;j<cols;j++)
            result[transpose ? j*rows+i : i*cols+j]=scale[i]*a.get();
        return result;
    }

    /** Row-major [length+2][54] including the start and end symbols. */
    float[] scores(String keys) { return scores(keys,null); }

    // A small hot loop gives ART a chance to compile it during cold start,
    // well before the entire inference routine becomes hot.
    private static void accumulate(float[] row,float[] w,int offset,float x,int out) {
        for(int c=0;c<out;c++) row[c]+=x*w[offset+c];
    }

    // Read and write the accumulator once for four nonzero features.
    // Preserve the original sequence of additions and the final partial group.
    private static void accumulate4(float[] a,float[] w,int n,int p,float x,int q,float y,
                                    int r,float z,int s,float t) {
        for (int c=0;c<n;c++)
            a[c]=a[c]+x*w[p+c]+y*w[q+c]+z*w[r+c]+t*w[s+c];
    }

    private static void grouped(float[] row,float[] weights,int width,float[] input,
                                int start,int columns) {
        int count=0,p=0,q=0,r=0;
        for(int j=0;j<columns;j++) {
            float x=input[start+j];
            if (x==0f) continue;
            if (count==3) {
                accumulate4(row,weights,width,p*width,input[start+p],q*width,input[start+q],
                        r*width,input[start+r],j*width,x);
                count=0;
            } else {
                if (count==0) p=j;
                else if (count==1) q=j;
                else r=j;
                count++;
            }
        }
        if (count>0) accumulate(row,weights,p*width,input[start+p],width);
        if (count>1) accumulate(row,weights,q*width,input[start+q],width);
        if (count>2) accumulate(row,weights,r*width,input[start+r],width);
    }

    float[] scores(String keys,java.util.function.BooleanSupplier cancelled) {
        int n=keys.length()+2;
        if (n>LIMIT+2) throw new IllegalArgumentException();
        if (cancelled!=null && cancelled.getAsBoolean()) return null;
        ByteBuffer nativeBlocks=blocks;
        float[] input=new float[(n+4)*(nativeBlocks==null ? width : embed)];
        for (int i=0;i<n;i++) {
            int symbol=i==0 ? 36 : i==n-1 ? 37 : ALPHABET.indexOf(keys.charAt(i-1));
            if (symbol<0) throw new IllegalArgumentException();
            System.arraycopy(embedding,symbol*embed,input,(i+2)*embed,embed);
        }
        if (nativeBlocks!=null) {
            float[] logits=new float[n*OUTPUT];
            try {
                if (inferArm64(nativeBlocks,input,logits,n,width))
                    return cancelled!=null && cancelled.getAsBoolean() ? null : calibrate(keys,logits);
            } catch (LinkageError unavailable) { /* fall through */ }
            useJava();
            input=Arrays.copyOf(input,(n+4)*width);
        }
        float[] output=new float[input.length],row=new float[width];
        for (int l=0;l<=depth;l++) {
            int in=l==0?embed:width, out=l==depth?OUTPUT:width;
            int kernel=l==0 ? 5 : l==depth ? 1 : 3;
            int columns=kernel*in, margin=2-kernel/2;
            float[] w=weights[l], b=bias[l];
            boolean skip=l>0 && (l&1)==0;
            // Clear the smaller-stride embedding buffer before the first reuse.
            if (l==1) Arrays.fill(output,0f);
            for(int i=0;i<n;i++) {
                if (cancelled!=null && cancelled.getAsBoolean()) return null;
                int start=(i+margin)*in, dest=l==depth ? i*out : (i+2)*out;
                System.arraycopy(b,0,row,0,out);
                if (!lite && l<depth) grouped(row,w,out,input,start,columns);
                else for(int j=0;j<columns;j++) {
                    float x=input[start+j];
                    if (x==0f) continue;
                    accumulate(row,w,j*out,x,out);
                }
                if (l==depth) System.arraycopy(row,0,output,dest,out);
                else if (lite) {
                    for (int c=0;c<out;c++)
                        output[dest+c]=Math.max(0f,row[c])+((l&1)==1 ? input[dest+c] : 0f);
                } else for(int c=0;c<out;c++)
                    output[dest+c]=Math.max(0f,row[c]+(skip ? output[dest+c] : 0f));
            }
            float[] swap=input; input=output; output=swap;
        }
        return calibrate(keys,input);
    }

    private static float[] calibrate(String keys,float[] input) {
        // Undo training weights on unchanged keys and empty gaps.
        for(int i=0;i<=keys.length();i++) {
            int p=(i+1)*OUTPUT;
            input[p+27+EMPTY]+=.91629073f;
            if (i<keys.length() && !KeyErrors.digit(keys.charAt(i)))
                input[p+keys.charAt(i)-'a']+=.597837f;
        }
        return input;
    }

    static final class Guess {
        final String keys;
        final float gain;
        final int edits;
        Guess(String keys,float gain,int edits) {
            this.keys=keys; this.gain=gain; this.edits=edits;
        }
    }

    private static final class Beam {
        final char[][] spelling=new char[BEAM][LIMIT+6];
        final float[] score=new float[BEAM];
        final int[] length=new int[BEAM], edits=new int[BEAM], state=new int[BEAM];
        int size;
    }

    Guess[] decode(String keys) { return decode(keys,null); }

    // Bias comes only from aggregate, explicitly confirmed local substitutions.
    Guess[] decode(String keys,float[] bias) {
        if (keys.length()<3 || keys.length()>LIMIT) return new Guess[0];
        return decode(keys,bias,scores(keys));
    }

    // The caller may share one convolution pass between the general beam and a
    // subsequent personalised beam. The general pass masks only impossible digits.
    Guess[] decode(String keys,float[] bias,float[] logits) {
        return decode(keys,bias,logits,null);
    }

    // A second beam can reject prefixes absent from the public dictionary.
    // It sees the same logits and never changes the free-form guesses.
    Guess[] decode(String keys,float[] bias,float[] logits,ReadingIndex index) {
        int n=keys.length();
        if (n<3 || n>LIMIT) return new Guess[0];
        int maxEdits=n>=10 ? 5 : n>=7 ? 4 : 2;
        Beam a=new Beam(), b=new Beam();
        int[] parents=new int[BEAM], letters=new int[BEAM];
        a.size=1;
        if (index!=null) a.state[0]=index.root;
        for (int step=0;step<=2*n;step++) {
            int i=step/2;
            boolean gap=step%2==0;
            char x=gap ? 0 : keys.charAt(i);
            boolean digit=KeyErrors.digit(x);
            int unchanged=gap || digit ? EMPTY : x-'a';
            int head=(i+1)*OUTPUT+(gap?27:0);
            int symbol=gap ? -1 : ALPHABET.indexOf(x);
            float max=-Float.MAX_VALUE;
            for (int q=0;q<=EMPTY;q++) {
                if (digit && (q==EMPTY || KeyErrors.verticalCost(x,(char)('a'+q))==KeyErrors.FAR)) {
                    logits[head+q]=-Float.MAX_VALUE;
                } else if (bias!=null && !gap && q!=EMPTY) {
                    logits[head+q]+=bias[symbol*26+q];
                }
                max=Math.max(max,logits[head+q]);
            }
            float origin=digit ? max : logits[head+unchanged];
            b.size=0;
            for (int q=0;q<=EMPTY;q++) {
                if (logits[head+q]<max-(index==null ? 5.25f : 8f) && (digit || q!=unchanged)) continue;
                float gain=logits[head+q]-origin;
                int edited=digit || q!=unchanged?1:0;
                for(int p=0;p<a.size;p++) {
                    int count=a.edits[p]+edited;
                    if (count>maxEdits) continue;
                    float score=a.score[p]+gain;
                    if (b.size==BEAM && b.score[BEAM-1]>=score) break;
                    int state=a.state[p];
                    if (index!=null) {
                        if (q!=EMPTY) state=index.next(state,q);
                        if (state<0 || (step==2*n && !index.complete(state))) continue;
                    }
                    int at=b.size;
                    while(at>0 && score>b.score[at-1]) {
                        if(at<BEAM) {
                            b.score[at]=b.score[at-1];
                            b.edits[at]=b.edits[at-1];
                            b.state[at]=b.state[at-1];
                            parents[at]=parents[at-1];
                            letters[at]=letters[at-1];
                        }
                        at--;
                    }
                    if (at>=BEAM) continue;
                    b.score[at]=score; b.edits[at]=count; b.state[at]=state;
                    parents[at]=p; letters[at]=q;
                    if (b.size<BEAM) b.size++;
                }
            }
            for (int j=0;j<b.size;j++) {
                int p=parents[j], len=a.length[p];
                System.arraycopy(a.spelling[p],0,b.spelling[j],0,len);
                if (letters[j]!=EMPTY) b.spelling[j][len++]=(char)('a'+letters[j]);
                b.length[j]=len;
            }
            Beam tmp=a; a=b; b=tmp;
        }
        Guess[] guesses=new Guess[a.size];
        for (int i=0;i<a.size;i++) guesses[i]=new Guess(
                new String(a.spelling[i],0,a.length[i]),a.score[i],a.edits[i]);
        return guesses;
    }
}
