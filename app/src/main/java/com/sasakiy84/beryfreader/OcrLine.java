package com.sasakiy84.beryfreader;

record OcrLine(float left, float top, float right, float bottom, String text, Kind kind) {
    enum Kind { TEXT, PAGE_NUMBER, RUBY, TABLE }

    boolean vertical() { return bottom - top > (right - left) * 1.2f; }
    float centerX() { return (left + right) / 2; }
    float centerY() { return (top + bottom) / 2; }
}
