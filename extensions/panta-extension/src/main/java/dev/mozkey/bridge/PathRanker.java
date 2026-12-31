// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.io.*;
import java.util.Base64;
import java.util.zip.InflaterInputStream;

/** Sorted by start, end, then approximate length. One 2.5 MB primitive buffer
 * rather than a heap of strings. Decompression and scoring run on the worker. */
final class PathRanker {
    static final PathRanker INSTANCE=load();
    // The first call initializes this class on the dictionary worker.
    static boolean warm() { return INSTANCE!=null; }
    private final byte[] words;
    private final int[] offsets=new int[677];
    private PathRanker(DataInputStream input) throws IOException {
        if (input.readInt()!=0x50475331) throw new IOException("bad path index");
        for(int i=0;i<offsets.length;i++) {
            offsets[i]=Integer.reverseBytes(input.readInt());
            if (offsets[i]<0 || offsets[i]>5_000_000 || i>0 && offsets[i]<offsets[i-1])
                throw new IOException("bad path range");
        }
        words=new byte[offsets[676]];
        input.readFully(words);
        if (input.read()!=-1 || offsets[0]!=0) throw new IOException();
        for(int i=0;i<676;i++) {
            int pos=offsets[i],limit=offsets[i+1];
            while (pos<limit) {
                if (pos+2>limit) throw new IOException();
                int n=words[pos+1];
                if (n<5 || n>24 || pos+2+n>limit) throw new IOException();
                for(int j=0;j<n;j++) {
                    byte c=words[pos+2+j];
                    if (c<'a' || c>'z') throw new IOException();
                }
                pos+=n+2;
            }
        }
    }
    private static PathRanker load() {
        try {
            byte[] packed=new byte[PathData.BYTES];
            int pos=0;
            for(String chunk:PathData.chunks()) {
                byte[] b=Base64.getDecoder().decode(chunk);
                System.arraycopy(b,0,packed,pos,b.length);
                pos+=b.length;
            }
            if (pos!=packed.length) return null;
            try (DataInputStream input=new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(packed)))) {
                return new PathRanker(input);
            }
        } catch(IOException | RuntimeException bad) {
            return null;
        }
    }
    // On weak paths, a deliberate long stroke may have missed an entire
    // corner. Look only at tightly anchored endpoints and a bounded length.
    void skipped(JapaneseGlide path) {
        int min=(int)(path.length*1.40f), max=(int)(path.length*2.95f)+36;
        for(int i=0;i<676;i++) {
            if (offsets[i]==offsets[i+1]) continue;
            float endpoints=path.endpoints(i/26,i%26);
            if (endpoints>.55f) continue;
            for(int p=offsets[i];p<offsets[i+1];) {
                int arc=words[p++]&255;
                if (arc>max) break;
                int n=words[p++];
                if (arc>=min && n>=5) path.compareSkipping(words,p,n,endpoints);
                p+=n;
            }
        }
    }

    void compare(JapaneseGlide path) {
        int min=(int)(path.length*1.22f), max=(int)(path.length*3.65f)+2;
        float limit=1.5f;
        for(int i=0;i<676;i++) if (offsets[i]!=offsets[i+1])
            limit=Math.min(limit,path.endpoints(i/26,i%26)+.43f);
        for(int i=0;i<676;i++) {
            if (offsets[i]==offsets[i+1]) continue;
            float endpoints=path.endpoints(i/26,i%26);
            if (endpoints>limit) continue;
            for(int p=offsets[i];p<offsets[i+1];) {
                int length=words[p++]&255;
                if (length>max) break;
                int n=words[p++];
                if (length>=min) path.compareIndexed(words,p,n,endpoints);
                p+=n;
            }
        }
    }
}
