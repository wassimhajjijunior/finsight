package com.finsight.accountservice.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

public final class Simultaneously {

    private Simultaneously() {
    }

    /** The barrier makes every thread wait for the others, so the calls really overlap. */
    public static <T> List<T> run(int times, IntFunction<T> call) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(times);
        try (ExecutorService executor = Executors.newFixedThreadPool(times)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    barrier.await();
                    return call.apply(index);
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
