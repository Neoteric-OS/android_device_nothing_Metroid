/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nothing.thirdparty;

interface IGlyphService {
    void setFrameColors(in int[] colors);
    void openSession();
    void closeSession();
    boolean register(String device);
    boolean registerSDK(String device, String version);
    boolean registerMatrixSDK(String device);
    void setMatrixColors(in int[] colors);
    void setGlyphMatrixTimeout(boolean timeout);
    void setAppMatrixColors(in int[] colors);
    void closeAppMatrix();
}
