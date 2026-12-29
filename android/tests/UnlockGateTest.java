package com.huici.mobile;

public final class UnlockGateTest {
    public static void main(String[] args) {
        expect(true, "", 2500, 0, 5000, 5100);
        expect(false, "current", 2500, 0, 5000, 5100);
        expect(false, "", 2500, 4000, 5000, 5100);
        expect(true, "", 500, 4000, 5000, 5100);
        expect(false, "", 50, 0, 5000, 5100);
        expect(false, "", 2500, 0, 5000, 5451);
        expect(true, "", 2500, 0, 5000, 5450);
        // Started at 4990, offline at first unlock (5000), sampled at 10050.
        expect(false, "", 5060, 5000, 10000, 10100);
        expect(false, "", 5000, 5000, 10000, 10100);
        expect(true, "", 3000, 5000, 10000, 10100);
        expect(false, "", 100, 5000, 10000, 10100);
        expect(false, "", 10, 5000, 10000, 10100);
        expect(false, "", 1500, 5000, 10000, 9999);
        if (!UnlockGate.inTime(5000, 5010, 5450, 441) ||
            UnlockGate.inTime(5000, 5010, 5450, 440) ||
            UnlockGate.inTime(5000, 5010, 5451, 25000)) {
            throw new AssertionError("UI dispatch must count against both deadlines");
        }
        // Vary the split between outbound and return latency. Neither an older
        // turn nor one started after the unlock may become eligible.
        for (int delay = 0; delay <= 450; delay++) {
            for (int sample = 0; sample <= delay; sample++) {
                expect(false, "", 5010 + sample, 5000, 10000, 10000 + delay);
                expect(false, "", Math.max(0, sample - 1), 5000, 10000, 10000 + delay);
                expect(true, "", 2500 + sample, 5000, 10000, 10000 + delay);
                expect(false, "current", 2500 + sample, 5000, 10000, 10000 + delay);
            }
        }
        System.out.println("Unlock policy verified.");
    }

    private static void expect(boolean expected, String alreadyShown, long age,
                               long previous, long unlocked, long received) {
        if (UnlockGate.eligible("current", alreadyShown, age, previous, unlocked, received) != expected) {
            throw new AssertionError("Unexpected eligibility for age " + age + ", previous unlock " + previous);
        }
    }
}
