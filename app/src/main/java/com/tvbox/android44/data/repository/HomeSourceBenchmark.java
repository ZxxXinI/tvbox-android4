package com.tvbox.android44.data.repository;

import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.ErrorKind;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.MacCmsClient;
import com.tvbox.android44.data.remote.MacCmsMapper;
import com.tvbox.android44.domain.model.ApiLine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Measures a real, uncached homepage request with the same mirror handling as normal browsing. */
public final class HomeSourceBenchmark {
    static final long TIMEOUT_MS = 4000L;
    public enum Status { AVAILABLE, EMPTY, TIMEOUT, FAILED }

    public static final class Probe {
        public final ApiLine source;
        public final Status status;
        public final long elapsedMs;

        Probe(ApiLine source, Status status, long elapsedMs) {
            this.source = source;
            this.status = status;
            this.elapsedMs = elapsedMs;
        }
    }

    public interface Listener {
        void onProgress(Probe result);
        void onComplete(List<Probe> ranked);
    }

    private final Executor worker;
    private final Executor main;
    private final MacCmsClient client = new MacCmsClient();

    public HomeSourceBenchmark(Executor worker, Executor main) {
        this.worker = worker;
        this.main = main;
    }

    public CancelScope scan(List<ApiLine> sources, Listener listener) {
        Scan scan = new Scan(new ArrayList<>(sources), listener);
        scan.fillSlots();
        return scan.scope;
    }

    private final class Scan {
        final CancelScope scope = new CancelScope();
        final List<ApiLine> sources;
        final Probe[] results;
        final Listener listener;
        int next;
        int running;

        Scan(List<ApiLine> sources, Listener listener) {
            this.sources = sources;
            this.listener = listener;
            results = new Probe[sources.size()];
        }

        // Only the UI thread schedules or delivers results. Queue at most three requests per scan.
        void fillSlots() {
            while (!scope.isCancelled() && running < AppConstants.SEARCH_MAX_CONCURRENT && next < sources.size()) {
                int index = next++;
                running++;
                worker.execute(() -> {
                    if (scope.isCancelled()) return;
                    Probe result = probe(sources.get(index), scope);
                    main.execute(() -> {
                        if (scope.isCancelled()) return;
                        results[index] = result;
                        running--;
                        listener.onProgress(result);
                        fillSlots();
                    });
                });
            }
            if (!scope.isCancelled() && next == sources.size() && running == 0) {
                List<Probe> ranked = new ArrayList<>(results.length);
                Collections.addAll(ranked, results);
                Collections.sort(ranked, (a, b) -> Long.compare(rank(a), rank(b)));
                listener.onComplete(ranked);
            }
        }
    }

    private Probe probe(ApiLine source, CancelScope scope) {
        long started = System.nanoTime();
        try {
            boolean hasContent = !MacCmsMapper.toPagedMovies(source,
                    client.queryPage(source, 1, null, TIMEOUT_MS, scope)).movies.isEmpty();
            return new Probe(source, hasContent ? Status.AVAILABLE : Status.EMPTY,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        } catch (IOException error) {
            return new Probe(source, ErrorKind.fromException(error) == ErrorKind.TIMEOUT
                    ? Status.TIMEOUT : Status.FAILED, 0);
        } catch (RuntimeException error) {
            return new Probe(source, Status.FAILED, 0);
        }
    }

    private static long rank(Probe probe) {
        return probe.status == Status.AVAILABLE ? probe.elapsedMs : Long.MAX_VALUE;
    }
}
