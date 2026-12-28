package elytraverse.client;

/** Extra 20-tick intervals to allow in a route estimate, never in a landing proof. */
public final class Unbreaking {
    private Unbreaking() {}

    private static final int MAX_WEAR = 432;
    private static final double EARLY_WEAR = 1e-5;
    private static final int[][] BONUS = {null, table(1), table(2), table(3)};

    public static int bonus(int spendable, int level) {
        if (level < 1 || level >= BONUS.length || spendable <= 0 || spendable > MAX_WEAR) return 0;
        return BONUS[level][spendable];
    }

    private static int[] table(int level) {
        // After n rolls, tail[d] = P(at least d points lost). The first n
        // above the threshold is usable: reaching d on that last roll is OK.
        // Iterate backwards to keep the previous roll's probabilities intact.
        double p = 1.0 / (level + 1);
        double[] tail = new double[MAX_WEAR + 1];
        tail[0] = 1;
        int[] extra = new int[tail.length];
        int next = 1;
        for (int n = 1; next <= MAX_WEAR; n++) {
            for (int d = Math.min(n, MAX_WEAR); d > 0; d--)
                tail[d] += p * (tail[d - 1] - tail[d]);
            while (next <= MAX_WEAR && tail[next] > EARLY_WEAR) {
                extra[next] = n - next;
                next++;
            }
        }
        return extra;
    }
}
