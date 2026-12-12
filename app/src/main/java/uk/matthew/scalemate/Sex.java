package uk.matthew.scalemate;

/** 0 = male, 1 = female, matching the Renpho body-fat curves. */
public enum Sex {
    MALE(0), FEMALE(1);

    public final int value;

    Sex(int value) {
        this.value = value;
    }

    public static Sex from(int v) {
        return v == 1 ? FEMALE : MALE;
    }

    public static Sex fromName(String name) {
        return "female".equalsIgnoreCase(name) ? FEMALE : MALE;
    }
}
