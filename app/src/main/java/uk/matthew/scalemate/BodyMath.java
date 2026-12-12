package uk.matthew.scalemate;

/**
 * Body-composition math ported from the QingNiu / Renpho family formulas
 * (community reverse engineering of the ES-CS20M platform).
 */
public final class BodyMath {

    private BodyMath() {}

    /** Round half-up to n decimal places. */
    static double round(double x, int n) {
        double scale = Math.pow(10, n);
        return Math.floor(x * scale + 0.5) / scale;
    }

    private static final double[] ALGO4 = {
            // index: sex*2 + (athlete?1:0)
            // {c_bmi, c_age, c_int}
            1.524, 0.103, -21.992,       // male, non-athlete
            0.7678, 0.0292, -6.5417,     // male, athlete
            1.545, 0.097, -12.689,       // female, non-athlete
            0.9310, 0.0326, -4.5527      // female, athlete
    };

    /** Body fat % from weight, height, age, sex and raw impedance (ohms). */
    public static double calculateBodyFat(double weightKg, double heightM, int age,
            Sex sex, int resistance, boolean athlete) {
        if (weightKg <= 0 || heightM <= 0 || resistance <= 0) return 0;
        double bmi = weightKg / (heightM * heightM);
        double heightCm = heightM * 100;
        double bf;
        if (!athlete) {
            double cBmi, cAge, cInt;
            if (sex == Sex.MALE) {
                cBmi = 1.524; cAge = 0.103; cInt = -21.992;
            } else {
                cBmi = 1.545; cAge = 0.097; cInt = -12.689;
            }
            bf = cBmi * bmi + cAge * age + cInt - 500.0 / resistance;
            return round(bf, 1);
        }
        int i = (sex == Sex.MALE ? 0 : 2) + 1;
        double cBmi = ALGO4[i * 3], cAge = ALGO4[i * 3 + 1], cInt = ALGO4[i * 3 + 2];
        bf = cBmi * bmi + cAge * age + cInt;
        return round(bf, 1);
    }

    public static double bmi(double weightKg, double heightM) {
        return round(weightKg / (heightM * heightM), 1);
    }

    public static double fatFreeMass(double weightKg, double bodyFat) {
        return clamp(round(weightKg * (100.0 - bodyFat) / 100.0, 2), 5, 200);
    }

    public static double bodyWater(Sex sex, double bodyFat) {
        double bwp = (sex == Sex.MALE ? 72.202 : 68.651)
                + (sex == Sex.MALE ? -0.72223 : -0.68725) * bodyFat;
        return clamp(round(bwp, 1), 20, 80);
    }

    public static double skeletalMuscle(Sex sex, double bodyFat) {
        double smp = (sex == Sex.MALE ? 64.713 : 58.390)
                + (sex == Sex.MALE ? -0.65508 : -0.58654) * bodyFat;
        return clamp(round(smp, 1), 17.5, 70);
    }

    public static double protein(Sex sex, double bodyFat) {
        double bpp = (sex == Sex.MALE ? 22.787 : 25.340)
                + (sex == Sex.MALE ? -0.22735 : -0.30245) * bodyFat;
        return clamp(round(bpp, 1), 5, 24);
    }

    public static double boneMass(double weightKg, Sex sex, double bodyFat) {
        double softLeanPct = round(
                (sex == Sex.MALE ? 94.992 : 93.988)
                        + (sex == Sex.MALE ? -0.94969 : -0.93960) * bodyFat, 1);
        double softLeanKg = clamp(round(weightKg * softLeanPct / 100.0, 2), 3.75, 110);
        double bfKg = bodyFat * weightKg / 100.0;
        return clamp(round(weightKg - softLeanKg - bfKg, 2), 1, 7);
    }

    public static double muscleMass(double weightKg, Sex sex, double bodyFat) {
        return round(weightKg - boneMass(weightKg, sex, bodyFat)
                - bodyFat * weightKg / 100.0, 2);
    }

    public static int bmr(double weightKg, Sex sex, double bodyFat) {
        double bone = boneMass(weightKg, sex, bodyFat);
        double bmr = (sex == Sex.MALE ? 372.7023 : 370.5818)
                + (sex == Sex.MALE ? 430.9015 : 359.6167) * bone;
        return (int) clamp(round(bmr, 0), 900, 2500);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
