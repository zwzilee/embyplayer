package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Standalone search surface. Only the three small controls refract the home background. */
public final class SearchPanel extends FrameLayout {
    private final Store store;
    private final String currentServerId;
    private final Runnable close;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(3, 3, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<Runnable>(), r -> { Thread t = new Thread(r, "emby-search"); t.setDaemon(true); return t; });
    private final List<Future<?>> pending = new ArrayList<>();
    private final View fallback;
    private final LinearLayout content;
    private final Glass.Panel backButton, scopeBar, searchField;
    private final ImageView backIcon, fieldIcon, idleSymbol;
    private final TextView hint;
    private final TextView title, allButton, currentButton, status;
    private final ProgressBar loading;
    private final EditText input;
    private final GridView grid;
    private final ResultAdapter adapter = new ResultAdapter();
    private final Rect visibleFrame = new Rect();
    private final int[] windowPosition = new int[2];
    private final android.view.ViewTreeObserver.OnGlobalLayoutListener legacyKeyboardLayout = () -> {
        if (isAttachedToWindow() && getHeight() > 0) applySafeArea(getHeight());
    };
    private int safeTop, safeBottom, safeLeft, safeRight, imeBottom;
    private View requestedBackdrop;
    private SearchData.Ticket ticket;
    private SearchData.State state;
    private long generation;
    private String query = "";
    private boolean currentOnly, open, disposed;
    private TextView[] categories;
    private String scopeType = "";
    private final Runnable debounce = () -> begin();
    private final Runnable accountWatch = new Runnable() {
        @Override public void run() {
            if (!open || disposed) return;
            if (ticket != null && !valid(ticket)) accountsChanged();
            main.postDelayed(this, 1000);
        }
    };

    public SearchPanel(Context context, Store store, String currentServerId, Runnable close) {
        super(context);
        this.store = store; this.currentServerId = currentServerId == null ? "" : currentServerId; this.close = close;
        UiStyle.protect(this);
        setClickable(true); setFocusableInTouchMode(true);
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);

        fallback = new View(context);
        fallback.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(fallback, new FrameLayout.LayoutParams(-1, -1));
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.HORIZONTAL);
        addView(content, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout sidebar = new LinearLayout(context);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        sidebar.setPadding(dp(16), dp(18), dp(12), dp(18));
        content.addView(sidebar, new LinearLayout.LayoutParams(dp(LayoutConfig.isTv(context) ? 300 : 248), -1));

        backButton = lens();
        backIcon = icon(new ControlGlyph());
        backButton.addView(backIcon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        backButton.setContentDescription("返回"); backButton.setFocusable(true);
        backButton.setOnClickListener(v -> requestClose());
        sidebar.addView(backButton, new LinearLayout.LayoutParams(dp(46), dp(46)));

        title = text("搜索", LayoutConfig.isTv(context)?28:24, Ui.TEXT);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.topMargin = dp(14); titleLp.bottomMargin = dp(10);
        sidebar.addView(title, titleLp);

        scopeBar = lens();
        LinearLayout scopes = new LinearLayout(context);
        scopes.setGravity(Gravity.CENTER_VERTICAL); scopes.setPadding(dp(3), dp(3), dp(3), dp(3));
        scopeBar.addView(scopes, new FrameLayout.LayoutParams(-1, -1));
        allButton = filter("全部", false); currentButton = filter("当前", true);
        scopes.addView(allButton, new LinearLayout.LayoutParams(0, -1, 1f));
        scopes.addView(currentButton, new LinearLayout.LayoutParams(0, -1, 1f));
        LinearLayout.LayoutParams scopeLp = new LinearLayout.LayoutParams(-1, dp(40));
        scopeLp.topMargin = dp(12); scopeLp.bottomMargin = dp(12);
        sidebar.addView(scopeBar, scopeLp);

        categories = new TextView[]{text("全部", 15, Ui.TEXT), text("电影", 15, Ui.TEXT),
                text("剧集", 15, Ui.TEXT)};
        for (int i = 0; i < categories.length; i++) {
            final int index = i;
            TextView item = categories[i];
            item.setGravity(Gravity.CENTER);
            item.setMaxLines(1); item.setEllipsize(TextUtils.TruncateAt.END);
            item.setFocusable(true); item.setClickable(true);
            item.setContentDescription(item.getText());
            item.setOnClickListener(v -> setCategory(index));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(LayoutConfig.isTv(context) ? 54 : 48));
            lp.bottomMargin = dp(8);
            sidebar.addView(item, lp);
        }

        FrameLayout pane = new FrameLayout(context);
        content.addView(pane, new LinearLayout.LayoutParams(0, -1, 1f));
        grid = new GridView(context);
        grid.setHorizontalSpacing(dp(12)); grid.setVerticalSpacing(dp(14));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setNumColumns(LayoutConfig.isTv(context)?5:3);
        grid.setClipToPadding(false); grid.setPadding(0, dp(2), 0, dp(8));
        grid.setSelector(android.R.color.transparent); grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(adapter); grid.setVisibility(INVISIBLE);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < adapter.rows.size()) choose(adapter.rows.get(position));
        });
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == SCROLL_STATE_TOUCH_SCROLL) hideIme();
            }
            @Override public void onScroll(AbsListView view, int first, int visible, int total) {}
        });
        pane.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        idleSymbol = icon(new LucideNavGlyph(LucideNavGlyph.SEARCH, 1.32f));
        pane.addView(idleSymbol, new FrameLayout.LayoutParams(dp(68), dp(68), Gravity.CENTER));
        hint = text("按 OK 打开键盘，或用遥控器直接输入", 13, Ui.TEXT_DIM);
        hint.setGravity(Gravity.CENTER); hint.setVisibility(GONE);
        hint.setTranslationY(dp(62));
        pane.addView(hint, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        loading = new ProgressBar(context, null, android.R.attr.progressBarStyleSmall);
        loading.setVisibility(GONE); loading.setContentDescription("正在搜索");
        pane.addView(loading, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        status = text("", 14, Ui.TEXT_DIM); status.setGravity(Gravity.CENTER);
        status.setVisibility(GONE);
        pane.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        searchField = lens(); searchField.setOnClickListener(v -> focusSearch());
        LinearLayout fieldRow = new LinearLayout(context); fieldRow.setGravity(Gravity.CENTER_VERTICAL);
        searchField.addView(fieldRow, new FrameLayout.LayoutParams(-1, -1));
        fieldIcon = icon(new LucideNavGlyph(LucideNavGlyph.SEARCH, 1.7f));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(21), dp(21));
        iconLp.setMarginStart(dp(17)); iconLp.setMarginEnd(dp(10));
        fieldRow.addView(fieldIcon, iconLp);
        input = new EditText(context);
        input.setTextSize(15); input.setIncludeFontPadding(false); input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true); input.setHint("搜索电影、剧集…");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setBackground(null); input.setPaddingRelative(0, 0, dp(12), 0);
        input.setOnKeyListener((view, keyCode, event) -> {
            if (event == null || event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                focusSearch();
                return true;
            }
            // A text field swallows the D-pad; hand the remote back to the page explicitly.
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                hideIme();
                View first = grid.getChildAt(0);
                if (first != null) { first.requestFocus(); return true; }
                if (grid.getChildCount() > 0 || grid.getAdapter() != null) { grid.requestFocus(); return true; }
                backButton.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { backButton.requestFocus(); return true; }
            return false;
        });
        fieldRow.addView(input, new LinearLayout.LayoutParams(0, -1, 1f));
        input.setShowSoftInputOnFocus(false);
        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(-1, dp(52));
        sidebar.addView(searchField, 2, fieldLp);

        paintCategories();

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (open && !disposed) schedule();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        input.setOnEditorActionListener((view, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (action != EditorInfo.IME_ACTION_SEARCH && !enter) return false;
            if (open && !disposed && (!enter || event.getAction() == KeyEvent.ACTION_UP)) {
                invalidateQuery(); begin(); hideIme();
            }
            return true;
        });
        setInsets(Ui.statusBar(context), 0, 0, 0, 0);
        applyAppearance(); setVisibility(GONE);
    }

    private void addHeaderSpacer(LinearLayout header) {
        View spacer = new View(getContext());
        spacer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
    }

    void applyAppearance() {
        Theme theme = Theme.get();
        for (Glass.Panel lens : new Glass.Panel[]{backButton, scopeBar, searchField}) lens.applyTheme(theme);
        fallback.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{WallContrast.over(Ui.BG, Ui.BG_ELEV, .55f), Ui.BG}));
        title.setTextSize(Glass.bounded(theme.style.titleSize + 2f, 22f, 38f));
        title.setTextColor(Ui.TEXT); title.setTypeface(UiStyle.typeface(getContext(), true));
        input.setTextColor(Ui.TEXT); input.setHintTextColor(Ui.TEXT_DIM);
        if (Build.VERSION.SDK_INT >= 29 && input.getTextCursorDrawable() != null) {
            Drawable cursor = input.getTextCursorDrawable().mutate();
            cursor.setTint(Ui.ACCENT); input.setTextCursorDrawable(cursor);
        }
        input.setTypeface(UiStyle.typeface(getContext(), false));
        backIcon.setColorFilter(Ui.ACCENT);
        fieldIcon.setColorFilter(Ui.TEXT_DIM);
        idleSymbol.setColorFilter(Ui.TEXT);
        idleSymbol.setAlpha(.30f);
        loading.setIndeterminateTintList(ColorStateList.valueOf(Ui.ACCENT));
        status.setTextColor(Ui.TEXT_DIM);
        updateScope();
        adapter.notifyDataSetChanged();
        requestLayout();
    }

    public void show() {
        if (disposed) return;
        open = true; setVisibility(VISIBLE); bringToFront(); bindBackdrop();
        if (Theme.get().style.animations) {
            content.setAlpha(0f);
            content.setTranslationY(dp(18));
            content.animate().alpha(1f).translationY(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.85f, 0.25f, 1f)).start();
        }
        // Opening search is for browsing first. The field takes focus so a remote can type at
        // once; the keyboard still only appears once it is clicked or confirmed with OK.
        input.requestFocus();
        main.removeCallbacks(accountWatch); main.postDelayed(accountWatch, 1000);
        schedule();
    }
    void searchAll(String term){if(!open||disposed||term==null||term.trim().isEmpty())return;currentOnly=false;updateScope();input.setText(term.trim());input.setSelection(input.length());invalidateQuery();begin();}
    public boolean isOpen() { return open && !disposed; }
    public void collapse() {
        if (!open) return;
        open = false; invalidateQuery(); main.removeCallbacks(accountWatch);
        hideIme(); input.clearFocus(); setVisibility(GONE);
    }
    public void dispose() {
        if (disposed) return;
        collapse(); disposed = true; workers.shutdownNow(); main.removeCallbacksAndMessages(null);
        requestedBackdrop = null;
        backButton.setBackdrop(null); scopeBar.setBackdrop(null); searchField.setBackdrop(null);
    }

    void setInsets(int top, int bottom, int left, int right, int ime) {
        if (safeTop == top && safeBottom == bottom && safeLeft == left && safeRight == right && imeBottom == ime) return;
        safeTop = top; safeBottom = bottom; safeLeft = left; safeRight = right; imeBottom = ime;
        requestLayout();
    }

    /** Measure once against the visible window. Never subtract IME and nav separately. */
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = View.MeasureSpec.getSize(widthSpec), height = View.MeasureSpec.getSize(heightSpec);
        applySafeArea(height);
        int inner = Math.max(1, width - content.getPaddingLeft() - content.getPaddingRight());
        LinearLayout.LayoutParams scopeLp = (LinearLayout.LayoutParams) scopeBar.getLayoutParams();
        int scopeWidth = Math.min(dp(200), Math.max(1, inner - dp(52)));
        if (scopeLp.width != scopeWidth) { scopeLp.width = scopeWidth; scopeBar.setLayoutParams(scopeLp); }
        int gap = grid.getHorizontalSpacing();
        int cols = SearchFrameGeometry.columns(inner, gap, dp(96));
        if (grid.getNumColumns() != cols) grid.setNumColumns(cols);
        super.onMeasure(widthSpec, heightSpec);
    }

    private void applySafeArea(int height) {
        int side = dp(Glass.bounded(Theme.get().style.pagePadding, 14f, 28f));
        int overlap = bottomOverlap(height);
        boolean tight = height - safeTop - overlap < dp(215);
        int l = safeLeft + side, r = safeRight + side;
        int t = safeTop + dp(tight ? 4 : 12), b = overlap + dp(tight ? 6 : 12);
        int titleVisibility = tight ? GONE : VISIBLE;
        if (title.getVisibility() != titleVisibility) title.setVisibility(titleVisibility);
        if (l != content.getPaddingLeft() || t != content.getPaddingTop()
                || r != content.getPaddingRight() || b != content.getPaddingBottom()) content.setPadding(l, t, r, b);
    }

    private int bottomOverlap(int height) {
        if (!isAttachedToWindow()) return Math.max(safeBottom, imeBottom);
        getLocationOnScreen(windowPosition);
        int bottom = windowPosition[1] + height;
        if (Build.VERSION.SDK_INT >= 30) {
            Activity activity = activity(getContext());
            int fullBottom = activity == null ? bottom
                    : activity.getWindowManager().getCurrentWindowMetrics().getBounds().bottom;
            return SearchFrameGeometry.bottomOverlap(fullBottom, bottom, safeBottom, imeBottom);
        }
        getWindowVisibleDisplayFrame(visibleFrame);
        return visibleFrame.isEmpty() ? safeBottom : Math.max(0, bottom - visibleFrame.bottom);
    }

    private static Activity activity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /** The visible homepage wallpaper/scrim or a safe local gradient. No scene that contains us. */
    public void setBackdrop(View source) { requestedBackdrop = source; bindBackdrop(); }
    private void bindBackdrop() {
        View source = requestedBackdrop;
        if (!safeBackdrop(source)) source = fallback;
        fallback.setVisibility(source == fallback ? VISIBLE : INVISIBLE);
        backButton.setBackdrop(source); scopeBar.setBackdrop(source); searchField.setBackdrop(source);
    }
    private boolean safeBackdrop(View source) {
        if (source == null || source == this) return false;
        for (ViewParent p = getParent(); p != null; p = p.getParent()) if (p == source) return false;
        for (ViewParent p = source.getParent(); p != null; p = p.getParent()) if (p == this) return false;
        return true;
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); bindBackdrop();
        if (Build.VERSION.SDK_INT < 30) getViewTreeObserver().addOnGlobalLayoutListener(legacyKeyboardLayout);
        if (open) { main.removeCallbacks(accountWatch); main.postDelayed(accountWatch, 1000); }
    }
    @Override protected void onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT < 30 && getViewTreeObserver().isAlive())
            getViewTreeObserver().removeOnGlobalLayoutListener(legacyKeyboardLayout);
        collapse(); super.onDetachedFromWindow();
    }
    @Override public void onRtlPropertiesChanged(int direction) {
        super.onRtlPropertiesChanged(direction);
        if (backIcon != null) backIcon.setScaleX(direction == LAYOUT_DIRECTION_RTL ? -1f : 1f);
    }
    private void requestClose() { if (close != null) close.run(); else collapse(); }
    private void focusSearch() {
        input.requestFocus();
        showIme();
        InputMethodManager ime = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (ime != null && input.isAttachedToWindow()) ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }
    private void showIme() {
        if (input == null) return;
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideIme() {
        if (input.getWindowToken() == null) return;
        InputMethodManager ime = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (ime != null) ime.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }
    private int dp(float value) { return Ui.dp(getContext(), value); }
    private Glass.Panel lens() {
        Glass.Panel view = new Glass.Panel(getContext());
        view.setSurfaceRadius(100f); view.setClearDensity(.27f);
        return view;
    }
    private ImageView icon(Drawable glyph) {
        ImageView view = new ImageView(getContext());
        view.setScaleType(ImageView.ScaleType.FIT_CENTER); view.setImageDrawable(glyph);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }
    private TextView text(String value, int size, int color) {
        TextView text = new TextView(getContext()); text.setText(value); text.setTextSize(size); text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL | Gravity.START); text.setIncludeFontPadding(false);
        text.setTypeface(UiStyle.typeface(getContext(), false));
        return text;
    }
    private TextView filter(String label, boolean current) {
        TextView view = text(label, 13, Ui.TEXT);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(4), 0, dp(4), 0);
        view.setMaxLines(1); view.setEllipsize(TextUtils.TruncateAt.END);
        view.setFocusable(true); view.setOnClickListener(v -> setScope(current));
        return view;
    }
    private static final String[] CATEGORY_TYPES = {"", "Movie", "Series"};
    private static final String[] CATEGORY_GENRES = {"", "", ""};

    private void setCategory(int index) {
        if (disposed) return;
        String next = CATEGORY_TYPES[index];
        if (next.equals(scopeType)) return;
        scopeType = next;
        paintCategories();
        if (open) schedule();
    }

    private void paintCategories() {
        if (categories == null) return;
        for (int i = 0; i < categories.length; i++) {
            boolean selected = CATEGORY_TYPES[i].equals(scopeType);
            TextView item = categories[i];
            item.setTextColor(selected ? UiStyle.colorContrast(Ui.ACCENT) : Ui.TEXT);
            item.setTypeface(UiStyle.typeface(getContext(), selected));
            Drawable fill = Ui.focusRing(selected ? Ui.ACCENT : Ui.alpha(Ui.TEXT, .06f), Ui.ACCENT, dp(28), dp(3));
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT, .16f)),
                    fill, Ui.round(Color.WHITE, dp(28))));
            item.setPadding(dp(6), 0, dp(6), 0);
        }
    }

    private void setScope(boolean current) {
        if (currentOnly == current || disposed || current && currentServerId.isEmpty()) return;
        currentOnly = current; updateScope(); if (open) schedule();
    }
    private void updateScope() {
        currentButton.setEnabled(!currentServerId.isEmpty());
        paintScope(allButton, !currentOnly, "全部服务器", "全部");
        paintScope(currentButton, currentOnly, "当前服务器", "当前");
    }
    private void paintScope(TextView view, boolean selected, String label, String shortLabel) {
        view.setText(shortLabel);
        view.setSelected(selected);
        view.setTextColor(selected ? UiStyle.colorContrast(Ui.ACCENT)
                : view.isEnabled() ? Ui.TEXT : Ui.alpha(Ui.TEXT, .46f));
        view.setTypeface(UiStyle.typeface(getContext(), selected));
        view.setContentDescription(label);
        Drawable fill = Ui.round(selected ? Ui.ACCENT : Color.TRANSPARENT, dp(32));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT, .16f)),
                fill, Ui.round(Color.WHITE, dp(32))));
    }

    private List<Server> snapshots() {
        List<Server> result = new ArrayList<>(); Set<String> ids = new LinkedHashSet<>();
        for (Server server : store.servers()) {
            if (Vault.hidden(server)) continue;
            if (server.id == null || server.id.isEmpty() || !server.signedIn() || server.userId == null || server.userId.isEmpty()) continue;
            if (currentOnly && !currentServerId.equals(server.id)) continue;
            if (ids.add(server.id)) result.add(Server.fromJson(server.toJson()));
        }
        return result;
    }
    private Map<String, String> identities(List<Server> servers) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Server server : servers) result.put(server.id, ServerConnections.identity(server));
        return result;
    }
    private boolean valid(SearchData.Ticket candidate) {
        return candidate != null && ticket == candidate && open && !disposed
                && candidate.matches(generation, query, identities(snapshots()));
    }
    private void invalidateQuery() {
        generation++; ticket = null; state = null; main.removeCallbacks(debounce);
        for (Future<?> future : pending) future.cancel(true);
        pending.clear(); workers.purge();
        adapter.set(Collections.<SearchData.Source>emptyList());
    }
    private void schedule() {
        invalidateQuery(); query = input.getText().toString().trim();
        showBody(false, query.isEmpty(), false, "");
        if (!query.isEmpty()) main.postDelayed(debounce, 350);
    }
    private void accountsChanged() {
        if (!open || disposed) return;
        schedule();
    }
    private void begin() {
        if (!open || disposed) return;
        query = input.getText().toString().trim(); if (query.isEmpty()) return;
        final List<Server> servers = snapshots();
        final SearchData.Ticket attempt = new SearchData.Ticket(generation, query, scopeType, identities(servers)); ticket = attempt;
        final SearchData.Batch batch = new SearchData.Batch(servers);
        render(attempt, batch.snapshot());
        for (Server snapshot : servers) {
            pending.add(workers.submit(() -> {
                if (Thread.currentThread().isInterrupted()) return;
                SearchData.Page page;
                try { page = SearchData.search(snapshot, attempt.query, attempt.types); }
                catch (Exception ignored) { page = SearchData.failure(snapshot, "搜索失败，请稍后重试"); }
                final SearchData.State update = batch.accept(page);
                if (Thread.currentThread().isInterrupted() || workers.isShutdown()) return;
                main.post(() -> {
                    if (ticket != attempt || generation != attempt.generation || !open || disposed) return;
                    if (!valid(attempt)) { accountsChanged(); return; }
                    render(attempt, update);
                });
            }));
        }
    }

    private void showBody(boolean results, boolean idle, boolean busy, String issue) {
        grid.setVisibility(results ? VISIBLE : INVISIBLE);
        idleSymbol.setVisibility(idle ? VISIBLE : GONE);
        hint.setVisibility(idle ? VISIBLE : GONE);
        loading.setVisibility(busy ? VISIBLE : GONE);
        status.setText(issue);
        status.setVisibility(issue.isEmpty() ? GONE : VISIBLE);
    }

    private void render(SearchData.Ticket attempt, SearchData.State update) {
        if (!valid(attempt) || state != null && update.revision < state.revision) return;
        state = update;
        // Same film from two servers remains two selectable cards.
        List<SearchData.Source> rows = new ArrayList<>();
        for (SearchData.Group group : update.groups) rows.addAll(group.sources);
        adapter.set(rows);
        if (!rows.isEmpty()) { showBody(true, false, false, ""); return; }
        if (!update.finished) { showBody(false, false, true, ""); return; }
        String issue = update.expected == 0 ? (currentOnly ? "当前服未登录" : "暂无已登录服务器")
                : update.failures == update.expected ? "暂时搜不到，请重试"
                : update.failures > 0 ? "未找到结果，部分服务器未响应" : "未找到结果";
        showBody(false, false, false, issue);
    }

    private void choose(SearchData.Source source) {
        final SearchData.Ticket attempt = ticket;
        if (!valid(attempt)) { accountsChanged(); return; }
        hideIme();
        openSource(attempt, source);
    }

    private void openSource(SearchData.Ticket attempt, SearchData.Source source) {
        if (!valid(attempt)) { accountsChanged(); return; }
        Server live = store.server(source.serverId);
        if (live == null || !ServerConnections.identity(live).equals(attempt.accounts.get(source.serverId))) { accountsChanged(); return; }
        DetailActivity.open(getContext(), source.serverId, source.itemId, source.name);
    }

    private final class ResultAdapter extends BaseAdapter {
        private List<SearchData.Source> rows = Collections.emptyList();
        void set(List<SearchData.Source> input) { rows = input; notifyDataSetChanged(); }
        @Override public int getCount() { return rows.size(); }
        @Override public SearchData.Source getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Card card;
            if (convertView == null) { card = new Card(); convertView = card.root; convertView.setTag(card); }
            else card = (Card) convertView.getTag();
            card.bind(getItem(position));
            final int index = position;
            convertView.setOnClickListener(v -> {
                if (index >= 0 && index < rows.size()) choose(rows.get(index));
            });
            return convertView;
        }
    }

    private final class Card {
        final LinearLayout root = new LinearLayout(getContext());
        final ImageView poster = new ImageView(getContext()) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                float ratio = Glass.bounded(Theme.get().style.posterAspect, 1.25f, 1.8f);
                setMeasuredDimension(width, Math.max(1, Math.round(width * ratio)));
            }
        };
        final TextView name = text("", 13, Ui.TEXT), meta = text("", 11, Ui.TEXT_DIM);
        final TextView sourceLabel = text("", 11, Ui.ACCENT);
        Card() {
            root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            root.setFocusable(true); root.setFocusableInTouchMode(true); root.setClickable(true);
            if (getResources().getConfiguration().smallestScreenWidthDp >= 600) {
                float s = 1.22f;
                name.setTextSize(13 * s); meta.setTextSize(11 * s); sourceLabel.setTextSize(11 * s);
            }
            float radius = dp(Glass.bounded(Theme.get().style.cardRadius, 10f, 26f));
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            poster.setBackground(Ui.roundStroke(WallContrast.over(Ui.CARD, Ui.ACCENT, .07f), radius, Math.max(1, dp(0.7f)), Ui.alpha(Ui.TEXT, 0.08f)));
            poster.setClipToOutline(true);
            poster.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(poster, new LinearLayout.LayoutParams(-1, -2));
            name.setTypeface(UiStyle.typeface(getContext(), true));
            for (TextView label : new TextView[]{name, meta, sourceLabel}) {
                label.setMaxLines(1); label.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = dp(label == name ? 7 : 3);
                root.addView(label, lp);
            }
            root.setForeground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT, .12f)),
                    null, Ui.round(Color.WHITE, radius)));
        }
        void bind(SearchData.Source source) {
            String kind = "Movie".equals(source.type) ? "电影" : "剧集";
            name.setText(source.name.isEmpty() ? "未命名" : source.name);
            meta.setText(source.year > 0 ? source.year + " · " + kind : kind);
            sourceLabel.setText(source.serverName);
            root.setContentDescription(name.getText() + "，" + meta.getText() + "，" + source.serverName);
            poster.setTag("imgloader_req".hashCode(), null); poster.setImageDrawable(null);
            if (valid(ticket) && !source.imageTag.isEmpty()) {
                Server snapshot = source.serverSnapshot();
                String url = EmbyApi.imageUrl(snapshot, source.itemId, "Primary", source.imageTag, 240);
                ImgLoader.load(url, EmbyApi.headers(snapshot, false), 240, poster);
            }
        }
    }

    private static final class ControlGlyph extends Drawable {
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        ControlGlyph() {
            ink.setColor(Color.WHITE); ink.setStyle(Paint.Style.STROKE); ink.setStrokeWidth(2f);
            ink.setStrokeCap(Paint.Cap.ROUND); ink.setStrokeJoin(Paint.Join.ROUND);
            path.moveTo(15, 4.5f); path.lineTo(7.5f, 12); path.lineTo(15, 19.5f);
        }
        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            int save = canvas.save(); canvas.translate(b.left, b.top);
            canvas.scale(b.width() / 24f, b.height() / 24f);
            canvas.drawPath(path, ink); canvas.restoreToCount(save);
        }
        @Override public void setAlpha(int alpha) { ink.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { ink.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
