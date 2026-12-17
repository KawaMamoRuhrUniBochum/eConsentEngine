package org.example.app.pdf;

/** Width of a text in PDF units (1/72 inch) for a font size. The PDF library provides the real one. */
public interface TextMeasurer {
    double width(String text, boolean bold, double size);
}
