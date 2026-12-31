// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.zip.InflaterInputStream;

/** Compact, read-only automaton for the bundled romaji spellings. */
final class ReadingIndex {
    static final ReadingIndex INSTANCE=open();
    private final int[] mask, first, target;
    final int root;

    private static ReadingIndex open() {
        try {
            byte[] zip=new byte[ReadingData.BYTES];
            int pos=0;
            for (String part:ReadingData.chunks()) {
                byte[] b=Base64.getDecoder().decode(part);
                System.arraycopy(b,0,zip,pos,b.length);
                pos+=b.length;
            }
            if (pos!=zip.length) return null;
            try (DataInputStream in=new DataInputStream(new java.io.BufferedInputStream(
                    new InflaterInputStream(new ByteArrayInputStream(zip)),32768))) {
                return new ReadingIndex(in);
            }
        } catch (IOException | RuntimeException invalid) {
            return null; // The free beam and normal dictionary still work.
        }
    }

    private static int read(DataInputStream in) throws IOException {
        return Integer.reverseBytes(in.readInt());
    }

    private ReadingIndex(DataInputStream in) throws IOException {
        if (in.readInt()!=0x50444931) throw new IOException("Bad spelling index");
        int nodes=read(in), edges=read(in);
        root=read(in);
        if (nodes<=0 || nodes>500000 || edges<1 || edges>1500000 || root<0 || root>=nodes)
            throw new IOException("Bad spelling index size");
        mask=new int[nodes];
        first=new int[nodes];
        target=new int[edges];
        for (int i=0;i<nodes;i++) mask[i]=read(in);
        for (int i=0;i<nodes;i++) {
            first[i]=read(in);
            if (first[i]<0 || first[i]>edges-Integer.bitCount(mask[i]&0x3ffffff)) throw new IOException();
        }
        for (int i=0;i<edges;i++) {
            target[i]=read(in);
            if (target[i]<0 || target[i]>=nodes) throw new IOException();
        }
        if (in.read()!=-1) throw new IOException();
    }

    int outgoing(int state) { return mask[state]&0x3ffffff; }

    int next(int state,int letter) {
        int bit=1<<letter;
        if ((mask[state]&bit)==0) return -1;
        return target[first[state]+Integer.bitCount(mask[state]&(bit-1))];
    }
    boolean complete(int state) { return (mask[state]&(1<<26))!=0; }
}
