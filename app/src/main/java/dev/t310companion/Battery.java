package dev.t310companion;

/**
 * Battery readings reported by the realme Buds T310.
 * A {@code null} level means the earbuds did not provide a valid reading for that component.
 */
final class Battery {
    static final int LOW = 20;
    static final int EMPTY = 5;

    Integer left;
    Integer right;
    Integer box;
    boolean chargingLeft;
    boolean chargingRight;
    boolean chargingBox;
    long updatedAt; // epoch millis of the last valid battery response, or 0

    Battery copy() {
        Battery c = new Battery();
        c.left = left;
        c.right = right;
        c.box = box;
        c.chargingLeft = chargingLeft;
        c.chargingRight = chargingRight;
        c.chargingBox = chargingBox;
        c.updatedAt = updatedAt;
        return c;
    }

    boolean hasAny() {
        return left != null || right != null || box != null;
    }

    Integer lowestBud() {
        if (left == null) return right;
        if (right == null) return left;
        return Math.min(left, right);
    }

    boolean isBeingWorn() {
        if (left == null && right == null) return true;
        int best = -1;
        if (left != null && !chargingLeft) best = left;
        if (right != null && !chargingRight) best = Math.max(best, right);
        return best > EMPTY;
    }
}
