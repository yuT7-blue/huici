package com.huici.mobile;

final class UnlockGate {
    static final long SHOW_WITHIN_MS = 450;

    private UnlockGate() {}

    static boolean inTime(long unlockedAt, long requestStart, long now, long validFor) {
        return now - unlockedAt <= SHOW_WITHIN_MS && now - requestStart < validFor;
    }

    static boolean eligible(String round, String consumed, long age, long previousUnlock,
                            long unlockedAt, long receivedAt) {
        long delay = receivedAt - unlockedAt;
        // The server sampled age somewhere between unlock and receipt. Only accept
        // if the entire possible start interval is between these two unlocks.
        return delay >= 0 && delay <= SHOW_WITHIN_MS && !round.equals(consumed) &&
            age > delay && (previousUnlock <= 0 || age < unlockedAt - previousUnlock);
    }
}
