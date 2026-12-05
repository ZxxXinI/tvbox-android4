package com.tvbox.android44.feature.platformlive;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.ui.ChipAdapter;
import com.tvbox.android44.common.ui.GridSpacingDecoration;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.data.remote.PlatformLiveClient;
import com.tvbox.android44.domain.model.PlatformLive;
import com.tvbox.android44.feature.live.LivePageHeader;
import com.tvbox.android44.feature.player.OkHttpDataSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 平台和分类固定在房间列表上方，播放层独立维护返回焦点。 */
public class PlatformLiveActivity extends BaseActivity implements Player.Listener {
    private StateLayout state;
    private TextView title;
    private TextView status;
    private RecyclerView list;
    private RecyclerView sitesList;
    private RecyclerView groupsList;
    private RecyclerView categoriesList;
    private ChipAdapter siteAdapter;
    private ChipAdapter groupAdapter;
    private ChipAdapter categoryAdapter;
    private PlatformAdapters.RoomAdapter roomAdapter;

    private View browser;
    private View playerOverlay;
    private Bundle roomFocus;
    private int playRequest;
    private com.google.android.exoplayer2.ui.PlayerView playerView;
    private ProgressBar playerBuffering;
    private TextView playerHint;
    private TextView playerError;
    private TextView playerToggle;
    private View playerLine;
    private View playerRetry;
    private View playerControls;
    private boolean started;
    private boolean pausedByUser;
    private boolean openingControls;

    private int browseRequest;
    private List<PlatformLive.Site> sites = java.util.Collections.emptyList();
    private List<PlatformLive.Category> groups = java.util.Collections.emptyList();
    private List<PlatformLive.Category> categories = java.util.Collections.emptyList();
    private PlatformLive.Site currentSite;
    private PlatformLive.Category currentGroup;
    private PlatformLive.Category currentCategory;
    private PlatformLive.Room currentRoom;

    private int roomsPage;
    private boolean roomsHasMore;
    private boolean loadingRooms;
    private boolean roomPageFailed;

    // 播放状态
    private SimpleExoPlayer player;
    private PlatformLive.Stream stream;
    private int candidateIndex = -1;
    private int refreshCount = 0;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hideHint = new Runnable() {
        @Override
        public void run() {
            playerHint.setVisibility(View.GONE);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_platform_live);
        browser = findViewById(R.id.platform_browse);
        state = findViewById(R.id.platform_state);
        title = findViewById(R.id.platform_title);
        status = findViewById(R.id.platform_status);
        list = findViewById(R.id.platform_list);
        list.addItemDecoration(new GridSpacingDecoration(Math.round(10 * getResources().getDisplayMetrics().density)));
        status.setOnClickListener(view -> {
            if (!loadingRooms && roomsHasMore) loadRooms(false);
        });
        LivePageHeader.bind(this, R.string.platform_live_title, R.string.settings_back_home, R.string.platform_source_address,
                this::finish, this::editPlatformSource);
        findViewById(R.id.live_browse_back).requestFocus();
        sitesList = findViewById(R.id.platform_sites);
        groupsList = findViewById(R.id.platform_groups);
        categoriesList = findViewById(R.id.platform_categories);
        siteAdapter = bindChips(sitesList, (chip, index) -> {
            if (currentSite == null || !chip.id.equals(currentSite.id)) selectSite(sites.get(index));
        });
        groupAdapter = bindChips(groupsList, (chip, index) -> {
            if (currentGroup == null || !chip.id.equals(currentGroup.id)) selectGroup(groups.get(index));
        });
        categoryAdapter = bindChips(categoriesList, (chip, index) -> {
            if (currentCategory == null || !chip.id.equals(currentCategory.id)) selectCategory(categories.get(index));
        });
        roomAdapter = new PlatformAdapters.RoomAdapter(this::enterPlayer);
        int width = getResources().getConfiguration().screenWidthDp;
        list.setLayoutManager(new GridLayoutManager(this, width >= 800 ? 4 : width >= 580 ? 3 : 2));
        list.setAdapter(roomAdapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy <= 0 || loadingRooms || !roomsHasMore || !list.isShown() || roomPageFailed) return;
                GridLayoutManager layout = (GridLayoutManager) list.getLayoutManager();
                if (layout.findLastVisibleItemPosition() >= roomAdapter.getItemCount() - 4) loadRooms(false);
            }
        });

        playerOverlay = findViewById(R.id.platform_player);
        playerView = findViewById(R.id.platform_player_view);
        playerBuffering = findViewById(R.id.platform_player_buffering);
        playerHint = findViewById(R.id.platform_player_hint);
        playerError = findViewById(R.id.platform_player_error);
        playerToggle = findViewById(R.id.platform_player_toggle);
        playerLine = findViewById(R.id.platform_player_line);
        playerRetry = findViewById(R.id.platform_player_retry);
        playerControls = findViewById(R.id.platform_controls);
        playerView.setUseController(false);
        playerView.setFocusableInTouchMode(true);
        playerView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        findViewById(R.id.platform_video_touch).setOnClickListener(view -> setPlayerControls(!playerControls.isShown()));
        TextView back = findViewById(R.id.platform_player_back);
        TvUi.leadingIcon(back, R.drawable.tv_ic_back);
        back.setOnClickListener(view -> exitPlayer());
        playerToggle.setOnClickListener(view -> {
            if (player == null) return;
            pausedByUser = player.getPlayWhenReady();
            player.setPlayWhenReady(!pausedByUser);
            playerToggle.setText(pausedByUser ? R.string.play : R.string.pause);
        });
        playerLine.setOnClickListener(view -> {
            if (stream == null || stream.candidates.size() < 2) return;
            candidateIndex = (candidateIndex + 1) % stream.candidates.size();
            playCandidate();
        });
        playerRetry.setOnClickListener(view -> startRoomPlayback(true));

        loadSites();
    }

    private ChipAdapter bindChips(RecyclerView row, ChipAdapter.OnChipClick onClick) {
        ChipAdapter adapter = new ChipAdapter(onClick, false);
        row.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        row.setAdapter(adapter);
        return adapter;
    }

    private void editPlatformSource() {
        SettingsRepository settings = TvBoxApp.get().settings();
        LivePageHeader.editAddress(this, R.string.platform_source_address, settings.platformLiveUrl(), address -> {
            settings.setPlatformLiveUrl(address);
            loadSites();
        });
    }

    private void loadSites() {
        final int request = beginCatalogLoad();
        sitesList.setVisibility(View.GONE);
        groupsList.setVisibility(View.GONE);
        categoriesList.setVisibility(View.GONE);
        currentSite = null;
        currentGroup = null;
        currentCategory = null;
        TvBoxApp.get().platformLive().sites(result -> {
            if (!isCurrent(request)) return;
            if (!result.isSuccess() || result.data() == null || result.data().isEmpty()) {
                state.showError(getString(R.string.platform_sites_error, hostOf()), this::loadSites);
                return;
            }
            sites = result.data();
            List<ChipAdapter.Chip> chips = new ArrayList<>();
            for (PlatformLive.Site site : sites) chips.add(new ChipAdapter.Chip(site.id, site.name, false));
            siteAdapter.setChips(chips);
            sitesList.setVisibility(View.VISIBLE);
            selectSite(sites.get(0));
        });
    }

    private String hostOf() {
        String address = TvBoxApp.get().settings().platformLiveUrl();
        okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(address == null ? "" : address);
        return url == null ? getString(R.string.not_selected) : url.host();
    }

    private void selectSite(PlatformLive.Site site) {
        currentSite = site;
        currentGroup = null;
        currentCategory = null;
        siteAdapter.setSelected(site.id);
        groupsList.setVisibility(View.GONE);
        categoriesList.setVisibility(View.GONE);
        final int request = beginCatalogLoad();
        TvBoxApp.get().platformLive().categories(site.id, null, result -> {
            if (!isCurrent(request)) return;
            if (!result.isSuccess() || result.data() == null) {
                showBrowseError(result, () -> selectSite(site));
                return;
            }
            groups = new ArrayList<>();
            for (PlatformLive.Category category : result.data()) {
                if (category.parentId == null || category.parentId.isEmpty()) groups.add(category);
            }
            if (groups.isEmpty()) {
                showCategories(result.data());
            } else {
                setCategoryChips(groupsList, groupAdapter, groups);
                selectGroup(groups.get(0));
            }
        });
    }

    private void selectGroup(PlatformLive.Category group) {
        currentGroup = group;
        currentCategory = null;
        groupAdapter.setSelected(group.id);
        categoriesList.setVisibility(View.GONE);
        final String site = currentSite.id;
        final int request = beginCatalogLoad();
        TvBoxApp.get().platformLive().categories(site, group.id, result -> {
            if (!isCurrent(request)) return;
            if (!result.isSuccess() || result.data() == null) {
                showBrowseError(result, () -> selectGroup(group));
                return;
            }
            if (result.data().isEmpty()) selectCategory(group);
            else showCategories(result.data());
        });
    }

    private void showCategories(List<PlatformLive.Category> items) {
        categories = items;
        if (categories.isEmpty()) {
            state.showEmpty(getString(R.string.platform_empty_rooms));
            return;
        }
        setCategoryChips(categoriesList, categoryAdapter, categories);
        selectCategory(categories.get(0));
    }

    private void setCategoryChips(RecyclerView row, ChipAdapter adapter, List<PlatformLive.Category> items) {
        List<ChipAdapter.Chip> chips = new ArrayList<>();
        for (PlatformLive.Category item : items) chips.add(new ChipAdapter.Chip(item.id, item.name, false));
        adapter.setChips(chips);
        row.scrollToPosition(0);
        row.setVisibility(View.VISIBLE);
    }

    private void selectCategory(PlatformLive.Category category) {
        currentCategory = category;
        categoryAdapter.setSelected(category.id);
        loadRooms(true);
    }

    private int beginCatalogLoad() {
        roomsPage = 0;
        roomsHasMore = false;
        loadingRooms = false;
        list.setVisibility(View.GONE);
        status.setVisibility(View.GONE);
        roomAdapter.clear();
        title.setText(R.string.live_catalog_heading);
        state.showLoading(null);
        return ++browseRequest;
    }

    private boolean isCurrent(int request) {
        return !isFinishing() && !isActivityDestroyed() && browseRequest == request;
    }

    private void loadRooms(boolean reset) {
        if (reset) {
            beginCatalogLoad();
            title.setText(currentCategory.name);
            list.scrollToPosition(0);
        }
        loadingRooms = true;
        roomPageFailed = false;
        if (!reset) status.setText(R.string.loading);
        final int page = roomsPage + 1;
        final int request = ++browseRequest;
        TvBoxApp.get().platformLive().rooms(currentSite.id, currentCategory.id, page, result -> {
            if (!isCurrent(request)) return;
            loadingRooms = false;
            if (!result.isSuccess() || result.data() == null) {
                if (reset) {
                    showBrowseError(result, () -> loadRooms(true));
                } else {
                    roomPageFailed = true;
                    status.setText(R.string.platform_rooms_retry);
                    status.setVisibility(View.VISIBLE);
                }
                return;
            }
            PlatformLiveClient.RoomsPage response = result.data();
            int added = roomAdapter.appendRooms(response.rooms);
            roomsPage = page;
            roomsHasMore = response.hasMore && added > 0;
            if (roomAdapter.getItemCount() == 0) {
                state.showError(getString(R.string.platform_empty_rooms), () -> loadRooms(true), false);
                return;
            }
            list.setVisibility(View.VISIBLE);
            state.showContent();
            if (!roomsHasMore && status.hasFocus()) list.requestFocus();
            status.setText(R.string.platform_load_more);
            status.setVisibility(roomsHasMore ? View.VISIBLE : View.GONE);
        });
    }

    private void showBrowseError(Result<?> result, Runnable retry) {
        String message = result.asFailure() == null ? getString(R.string.platform_empty_rooms)
                : result.asFailure().userMessage;
        View current = getCurrentFocus();
        state.showError(message, retry::run, current == null || !current.isShown());
    }

    private void enterPlayer(PlatformLive.Room room) {
        currentRoom = room;
        roomFocus = new Bundle();
        roomFocus.putInt("list", R.id.platform_list);
        roomFocus.putLong("item", PageFocusState.stableId(room.dedupeKey()));
        browser.setVisibility(View.GONE);
        playerOverlay.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setPlayerControls(true);
        startRoomPlayback(false);
    }

    private void startRoomPlayback(boolean refresh) {
        main.removeCallbacksAndMessages(null);
        releasePlayer();
        refreshCount = 0;
        candidateIndex = -1;
        stream = null;
        pausedByUser = false;
        playerToggle.setText(R.string.pause);
        playerRetry.setVisibility(View.GONE);
        playerToggle.setVisibility(View.GONE);
        playerLine.setVisibility(View.GONE);
        playerError.setVisibility(View.GONE);
        playerBuffering.setVisibility(View.VISIBLE);
        findViewById(R.id.platform_player_back).requestFocus();
        showPlayerHint(currentRoom.title == null || currentRoom.title.isEmpty()
                ? currentRoom.roomId : currentRoom.title, true);
        resolveAndPlay(refresh);
    }

    private void resolveAndPlay(boolean refresh) {
        final int request = ++playRequest;
        TvBoxApp.get().platformLive().resolve(currentRoom.siteId, currentRoom.roomId, refresh, result -> {
            if (isFinishing() || isActivityDestroyed() || request != playRequest
                    || playerOverlay.getVisibility() != View.VISIBLE) return;
            if (result.isSuccess() && result.data() != null && !result.data().candidates.isEmpty()) {
                stream = result.data();
                candidateIndex = 0;
                playCandidate();
            } else {
                String message = result.asFailure() == null ? "未获取到可播放地址，房间可能未开播"
                        : result.asFailure().userMessage;
                showPlaybackError(message);
            }
        });
    }

    private void showPlaybackError(String message) {
        releasePlayer();
        playerBuffering.setVisibility(View.GONE);
        playerError.setText(message);
        playerError.setVisibility(View.VISIBLE);
        playerToggle.setVisibility(View.GONE);
        playerLine.setVisibility(View.GONE);
        playerRetry.setVisibility(View.VISIBLE);
        setPlayerControls(true);
        playerRetry.requestFocus();
    }

    private void playCandidate() {
        if (stream == null || candidateIndex < 0
                || candidateIndex >= stream.candidates.size()) {
            onAllCandidatesFailed();
            return;
        }
        PlatformLive.StreamCandidate c = stream.candidates.get(candidateIndex);
        releasePlayer();
        player = new SimpleExoPlayer.Builder(this).build();
        player.addListener(this);
        playerView.setPlayer(player);
        OkHttpDataSource.Factory base =
                new OkHttpDataSource.Factory(HttpClients.client(), HttpClients.DEFAULT_UA);
        for (Map.Entry<String, String> h : stream.headers.entrySet()) {
            base.setDefaultRequestProperty(h.getKey(), h.getValue());
        }
        DataSource.Factory dsFactory = new DefaultDataSourceFactory(this, base);
        MediaItem item = MediaItem.fromUri(c.url);
        MediaSource source;
        if (c.url.toLowerCase(java.util.Locale.ROOT).contains(".m3u8")) {
            source = new HlsMediaSource.Factory(dsFactory).createMediaSource(item);
        } else {
            source = new DefaultMediaSourceFactory(dsFactory).createMediaSource(item);
        }
        player.setMediaSource(source);
        player.prepare();
        player.setPlayWhenReady(started && !pausedByUser);
        playerError.setVisibility(View.GONE);
        playerToggle.setVisibility(View.VISIBLE);
        playerLine.setVisibility(stream.candidates.size() > 1 ? View.VISIBLE : View.GONE);
        playerBuffering.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String roomTitle = currentRoom.title == null || currentRoom.title.isEmpty()
                ? currentRoom.roomId : currentRoom.title;
        showPlayerHint(roomTitle + " · " + getString(R.string.platform_line_status,
                candidateIndex + 1, stream.candidates.size()), true);
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (player == null) {
            return;
        }
        if (state == Player.STATE_READY) {
            playerBuffering.setVisibility(View.GONE);
        } else if (state == Player.STATE_BUFFERING) {
            playerBuffering.setVisibility(View.VISIBLE);
        } else if (state == Player.STATE_ENDED) {
            // 直播流结束：切下一候选
            tryNextCandidate();
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        tryNextCandidate();
    }

    /** 当前临时地址可重取两次（退避）；全部候选失效后 refresh=1 强制刷新。 */
    private void tryNextCandidate() {
        if (stream == null || playerOverlay.getVisibility() != View.VISIBLE) {
            return;
        }
        candidateIndex++;
        if (candidateIndex < stream.candidates.size()) {
            showPlayerHint("线路中断，切换到 " + stream.candidates.get(candidateIndex).name, false);
            playCandidate();
            return;
        }
        // 候选用尽：同一地址重取（最多 2 次，退避）
        refreshCount++;
        if (refreshCount <= 2) {
            long backoff = 1500L * refreshCount;
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing() && playerOverlay.getVisibility() == View.VISIBLE) {
                        showPlayerHint("正在恢复直播地址（" + refreshCount + "/2）…", true);
                        resolveAndPlay(false);
                    }
                }
            }, backoff);
            return;
        }
        onAllCandidatesFailed();
    }

    private void onAllCandidatesFailed() {
        // 最后手段：强制刷新临时地址
        if (refreshCount <= 3) {
            refreshCount++;
            showPlayerHint("正在强制刷新播放地址…", true);
            resolveAndPlay(true);
            return;
        }
        showPlaybackError("直播暂时不可用，请稍后重试或返回房间列表");
    }

    private void showPlayerHint(String text, boolean longer) {
        playerHint.setText(text);
        playerHint.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideHint);
        main.postDelayed(hideHint, longer ? 4000 : 2500);
    }

    private void exitPlayer() {
        ++playRequest;
        releasePlayer();
        playerOverlay.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        browser.setVisibility(View.VISIBLE);
        main.removeCallbacksAndMessages(null);
        PageFocusState.restore(list, roomFocus);
        roomFocus = null;
    }

    private void releasePlayer() {
        if (player != null) {
            player.removeListener(this);
            player.release();
            player = null;
        }
        playerView.setPlayer(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setPlayerControls(boolean visible) {
        if (!visible && playerError.isShown()) return;
        playerControls.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) findViewById(R.id.platform_player_back).requestFocus();
        else playerView.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (playerOverlay.getVisibility() != View.VISIBLE) return super.dispatchKeyEvent(event);
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || (openingControls && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER))) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                openingControls = false;
                if (!event.isCanceled()) setPlayerControls(!playerControls.isShown());
            }
            return true;
        }
        if (!playerControls.isShown() && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) openingControls = true;
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (playerOverlay.getVisibility() == View.VISIBLE) exitPlayer();
        else super.onBackPressed();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (player != null) player.setPlayWhenReady(!pausedByUser);
    }

    @Override
    protected void onStop() {
        started = false;
        openingControls = false;
        if (player != null) player.setPlayWhenReady(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
