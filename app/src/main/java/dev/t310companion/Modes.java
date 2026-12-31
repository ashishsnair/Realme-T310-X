package dev.t310companion;

/** Noise-control labels outside the web view. */
final class Modes {
    private Modes() {}

    static int label(String mode) {
        if ("ANC".equals(mode) || "ANC_MAX".equals(mode)) return R.string.mode_anc;
        if ("ANC_MILD".equals(mode)) return R.string.mode_mild;
        if ("ANC_MODERATE".equals(mode)) return R.string.mode_moderate;
        if ("ANC_SMART".equals(mode)) return R.string.mode_smart;
        if ("TRANSPARENCY".equals(mode)) return R.string.mode_transparency;
        return R.string.mode_normal;
    }
}
