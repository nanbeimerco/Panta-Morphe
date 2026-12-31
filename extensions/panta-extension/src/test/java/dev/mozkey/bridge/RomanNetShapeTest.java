// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

/** PQR2 shape checks independent of external training files. */
public class RomanNetShapeTest {
    private static ByteBuffer header(int width,int depth,int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .put(new byte[]{'P','Q','R','2'}).putShort((short)width).putShort((short)depth);
    }

    // Send a and b through the last channel of every layer. The four
    // residual additions double the input four times. Output 52 has no
    // post-inference calibration, so we can check its exact value.
    private static RomanNet identity(int width,int bytes) {
        ByteBuffer b=header(width,9,bytes);
        b.putFloat(1f).putFloat(1f);
        b.position(8+39*4);
        b.put(b.position()+31,(byte)1);
        b.put(b.position()+63,(byte)2);
        b.position(b.position()+39*32);
        for(int i=0;i<=9;i++) {
            int out=i==9 ? 54 : width, row=i==9 ? 52 : out-1;
            int in=i==0 ? 32 : width, kernel=i==0 ? 5 : i==9 ? 1 : 3;
            int cols=in*kernel;
            b.putFloat(b.position()+4*row,1f);
            b.put(b.position()+4*out+row*cols+(kernel/2+1)*in-1,(byte)1);
            b.position(b.position()+(cols+8)*out);
        }
        assertFalse(b.hasRemaining());
        return new RomanNet(b.array());
    }

    private static void verify(int width,int bytes) {
        RomanNet net=identity(width,bytes);
        assertFalse(net.lite);
        String input="ab".repeat(RomanNet.LIMIT/2);
        float[] scores=net.scores(input);
        for(int i=0;i<input.length();i++)
            assertEquals(i%2==0 ? 16f : 32f,scores[(i+1)*54+52],0f);
        assertNull(net.scores(input,()->true));
        assertThrows(IllegalArgumentException.class,()->net.scores(input+"a"));
    }

    @Test public void supportsCurrentAndExpandedPqr2AtMaximumInputLength() {
        verify(96,250484);
        verify(128,431668);
        verify(160,662004);
        verify(384,3650612);
        verify(640,10015284);
        verify(768,14377268);
    }

    @Test public void rejectsOversizedIncompatibleOrIncompletePayloadsBeforeAllocation() {
        for(int width:new int[]{-1,0,64,97,769,800,32736}) {
            IllegalArgumentException e=assertThrows(IllegalArgumentException.class,
                    ()->new RomanNet(header(width,9,8).array()));
            assertEquals("Unsupported architecture",e.getMessage());
        }
        assertThrows(IllegalArgumentException.class,()->new RomanNet(header(640,8,8).array()));
        assertThrows(IllegalArgumentException.class,()->new RomanNet(header(768,9,8).array()));
    }
}
