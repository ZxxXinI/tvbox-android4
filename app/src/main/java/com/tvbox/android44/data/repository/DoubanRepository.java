package com.tvbox.android44.data.repository;

import android.content.Context;

import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.ErrorKind;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.local.DoubanCache;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.DoubanClient;
import com.tvbox.android44.data.remote.DoubanMapper;
import com.tvbox.android44.data.remote.dto.DoubanHotResponseDto;
import com.tvbox.android44.domain.model.DoubanHotItem;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;


/** Loads and caches Douban pages off the main thread. */
public class DoubanRepository {

    public interface Callback {
        void onResult(Result<HotPage> result);
    }

    public static final class HotPage {
        public final List<DoubanHotItem> items;
        public final boolean hasMore;

        private HotPage(List<DoubanHotItem> items, boolean hasMore) {
            this.items = items;
            this.hasMore = hasMore;
        }
    }

    private final ExecutorService executor;
    private final DoubanClient client;
    private final DoubanCache cache;

    public DoubanRepository(ExecutorService executor, Context context) {
        this(executor, context, new DoubanClient());
    }

    public DoubanRepository(ExecutorService executor, Context context, DoubanClient client) {
        this.executor = executor;
        this.cache = new DoubanCache(context);
        this.client = client;
    }

    public RequestHandle hot(String category, int page, Callback cb) {
        int offset = (page - 1) * AppConstants.DOUBAN_PAGE_SIZE;
        CancelScope scope = new CancelScope();
        Future<?> task = executor.submit(() -> {
            Result<HotPage> result = load(category, offset, scope);
            TvBoxApp.get().executors().main(() -> {
                if (!scope.isCancelled()) cb.onResult(result);
            });
        });
        return new RequestHandle(scope, task);
    }

    private Result<HotPage> load(String category, int offset, CancelScope scope) {
        String key = DoubanCache.keyOf(category, offset);
        DoubanCache.Entry fresh = cache.getFresh(key, System.currentTimeMillis());
        if (fresh != null && fresh.ok && fresh.items != null) return fromCache(fresh);
        try {
            int limit = AppConstants.DOUBAN_PAGE_SIZE;
            DoubanHotResponseDto response = client.recentHot(category, offset, limit, scope);
            List<DoubanHotItem> items = DoubanMapper.toItems(response);
            int count = response.items.size();
            long total = response.totalLong();
            boolean hasMore = count > 0 && (total > 0 ? offset + count < total : count >= limit);
            if (!scope.isCancelled() && !items.isEmpty()) {
                cache.put(key, items, total, hasMore, System.currentTimeMillis());
            }
            return new Result.Success<>(new HotPage(items, hasMore), "douban", false);
        } catch (Exception error) {
            DoubanCache.Entry stale = cache.getStale(key);
            if (stale != null && stale.ok && stale.items != null && !stale.items.isEmpty()) {
                return fromCache(stale);
            }
            ErrorKind kind = ErrorKind.fromException(error);
            return new Result.Failure<>(kind, kind.userMessage(), error);
        }
    }

    private static Result<HotPage> fromCache(DoubanCache.Entry entry) {
        boolean hasMore = entry.hasMore != null ? entry.hasMore : entry.items.size() >= AppConstants.DOUBAN_PAGE_SIZE;
        return new Result.Success<>(new HotPage(entry.items, hasMore), "douban", true);
    }

    public static final class RequestHandle {
        private final CancelScope scope;
        private final Future<?> task;

        RequestHandle(CancelScope scope, Future<?> task) {
            this.scope = scope;
            this.task = task;
        }

        public void cancel() {
            scope.cancel();
            task.cancel(true);
        }
    }
}
