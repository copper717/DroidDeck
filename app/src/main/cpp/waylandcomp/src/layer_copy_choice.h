#ifndef DD_LAYER_COPY_CHOICE_H
#define DD_LAYER_COPY_CHOICE_H

/* Exact UNORM copies need no filtering, scaling or format conversion. */
static inline int dd_layer_copy_allowed(int available, int same_format, int unorm8,
                                        int sw, int sh, int dw, int dh) {
    return available && same_format && unorm8 && sw > 0 && sh > 0 && sw == dw && sh == dh;
}

#endif
