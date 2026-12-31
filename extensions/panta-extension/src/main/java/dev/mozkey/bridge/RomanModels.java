// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.util.Base64;

/** Load the requested model once. The other tiers do not allocate at startup. */
final class RomanModels {
    private RomanModels() {}

    static final class Ultra {
        static final RomanNet NETWORK = decode(RomanLiteWeights.BYTES, RomanLiteWeights.chunks());
    }

    static final class Standard {
        static final RomanNet NETWORK = decode(RomanWeights.BYTES, RomanWeights.chunks());
    }

    static final class Full {
        static final RomanNet NETWORK = decode(RomanLargeWeights.BYTES, RomanLargeWeights.chunks());
    }

    private static RomanNet decode(int size, String[] chunks) {
        if (size <= 0 || size > RomanNet.MAX_BYTES) return null;
        try {
            byte[] data = new byte[size];
            int position = 0;
            for (String chunk : chunks) {
                byte[] decoded = Base64.getDecoder().decode(chunk);
                System.arraycopy(decoded, 0, data, position, decoded.length);
                position += decoded.length;
            }
            return position == size ? new RomanNet(data) : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
