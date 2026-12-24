package com.gtnhrts.rts.ui.kit.theme;

/** Pure easing curves; input progress is clamped to [0,1] before evaluation. */
public enum Easing {
    LINEAR {
        @Override
        public double apply(double t) {
            return clamp(t);
        }
    },
    EASE_OUT {
        @Override
        public double apply(double t) {
            double x = clamp(t);
            double inverse = 1.0d - x;
            return 1.0d - inverse * inverse;
        }
    },
    EASE_IN_OUT {
        @Override
        public double apply(double t) {
            double x = clamp(t);
            if (x < 0.5d) {
                return 2.0d * x * x;
            }
            double inverse = 1.0d - x;
            return 1.0d - 2.0d * inverse * inverse;
        }
    };

    public abstract double apply(double t);

    public double ease(double t) {
        return apply(t);
    }

    protected static double clamp(double value) {
        if (Double.isNaN(value) || value <= 0.0d) {
            return 0.0d;
        }
        return value >= 1.0d ? 1.0d : value;
    }
}
