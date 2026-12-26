package com.psiphon3.psiphonlibrary;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.snackbar.Snackbar;
import com.psiphon3.R;
import com.psiphon3.psiphonlibrary.ServerHistoryStore.Entry;
import com.psiphon3.psiphonlibrary.ServerHistoryStore.State;

import net.grandcentrix.tray.AppPreferences;
import net.grandcentrix.tray.core.OnTrayPreferenceChangeListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Servers screen: pinned (tried first, drag to reorder), recent, and avoided (tried last)
 * servers, identified only by their salted per-install code.
 */
public class ServersActivity extends LocalizedActivities.AppCompatActivity {
    private static final int MENU_CLEAR_HISTORY = 1;

    private ServerHistoryStore store;
    private ServersAdapter adapter;
    /** The user's protocol limit, read on each reload; null means no limit. */
    @Nullable
    private Set<String> allowedProtocols;
    private ItemTouchHelper itemTouchHelper;
    private View content;
    private View emptyView;
    private boolean isEmpty = true;
    private boolean dragging = false;
    /** The pinned row being dragged, if any: it keeps its lifted look until dropped. */
    @Nullable
    private RowHolder dragHolder;
    @Nullable
    private AlertDialog clearDialog;
    @Nullable
    private BottomSheetDialog serverSheet;
    // Tray keeps listeners in a WeakHashMap: hold a strong reference.
    private final OnTrayPreferenceChangeListener storeListener = items -> {
        if (!dragging) {
            reload();
        }
    };

    /** Summary for the Settings entry: "3 pinned · 6 recent". */
    public static String getSettingsSummary(Context context) {
        Map<String, Entry> all = new ServerHistoryStore(context).loadAll();
        int pinned = ServerHistoryStore.pinned(all).size();
        int recent = ServerHistoryStore.recent(all).size();
        if (all.isEmpty()) {
            return context.getString(R.string.servers_settings_summary_empty);
        }
        return context.getString(R.string.servers_settings_summary,
                ServerUi.number(pinned), ServerUi.number(recent));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_servers);
        setTitle(R.string.servers_title);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
        }

        store = new ServerHistoryStore(this);
        content = findViewById(R.id.serversContent);
        emptyView = findViewById(R.id.serversEmpty);

        RecyclerView list = findViewById(R.id.serversList);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ServersAdapter();
        list.setAdapter(adapter);
        itemTouchHelper = new ItemTouchHelper(new DragCallback());
        itemTouchHelper.attachToRecyclerView(list);
    }

    /**
     * A row's slice of its section card: top corners on the first row, bottom corners
     * on the last, and a ripple clipped to that shape.
     */
    private static Drawable cardRowBackground(Context c, boolean first, boolean last) {
        float r = ServerUi.dp(c, 24);
        float top = first ? r : 0;
        float bottom = last ? r : 0;
        float[] radii = {top, top, top, top, bottom, bottom, bottom, bottom};
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(ContextCompat.getColor(c, R.color.servers_surface));
        shape.setCornerRadii(radii);
        int ripple = ContextCompat.getColor(c, R.color.servers_ripple);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            return new RippleDrawable(ColorStateList.valueOf(ripple), shape, null);
        }
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(ContextCompat.getColor(c, R.color.servers_surface2));
        pressed.setCornerRadii(radii);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[0], shape);
        return states;
    }

    @Override
    protected void onResume() {
        super.onResume();
        store.registerListener(storeListener);
        reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        store.unregisterListener(storeListener);
    }

    @Override
    protected void onDestroy() {
        if (clearDialog != null) {
            clearDialog.dismiss();
            clearDialog = null;
        }
        if (serverSheet != null) {
            serverSheet.dismiss();
            serverSheet = null;
        }
        super.onDestroy();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_CLEAR_HISTORY, Menu.NONE, R.string.servers_menu_clear_history)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem item = menu.findItem(MENU_CLEAR_HISTORY);
        if (item != null) {
            item.setVisible(!isEmpty);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_CLEAR_HISTORY) {
            showClearHistoryDialog();
            return true;
        }
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // -----------------------------------------------------------------------------------------

    private void reload() {
        Map<String, Entry> all = store.loadAll();
        List<Entry> pinned = ServerHistoryStore.pinned(all);
        List<Entry> recent = ServerHistoryStore.recent(all);
        List<Entry> avoided = ServerHistoryStore.avoided(all);

        boolean wasEmpty = isEmpty;
        isEmpty = all.isEmpty();
        content.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        if (wasEmpty != isEmpty) {
            invalidateOptionsMenu();
        }

        allowedProtocols = ServerUi.allowedProtocols(this);
        List<Item> items = new ArrayList<>();
        if (anyExcluded(all.values())) {
            items.add(Item.hint(getString(R.string.servers_excluded_hint,
                    getString(R.string.moreOptions),
                    getString(R.string.protocolSelectionPreferenceTitle))));
        }
        if (!pinned.isEmpty()) {
            items.add(Item.section(getString(R.string.servers_section_pinned),
                    getString(R.string.servers_section_pinned_hint)));
            for (Entry e : pinned) {
                items.add(Item.row(e));
            }
            String hint = regionHint(pinned);
            if (hint != null) {
                items.add(Item.hint(hint));
            }
        }
        if (!recent.isEmpty()) {
            items.add(Item.section(getString(R.string.servers_section_recent),
                    getString(R.string.servers_section_recent_hint)));
            for (Entry e : recent) {
                items.add(Item.row(e));
            }
            items.add(Item.footer(getString(R.string.servers_recent_footer,
                    ServerUi.number(ServerHistoryStore.MAX_RECENT))));
        }
        if (!avoided.isEmpty()) {
            items.add(Item.section(getString(R.string.servers_section_avoided),
                    ServerUi.number(avoided.size())));
            for (Entry e : avoided) {
                items.add(Item.row(e));
            }
        }
        adapter.setItems(items);
    }

    private boolean anyExcluded(Iterable<Entry> entries) {
        for (Entry e : entries) {
            if (ServerUi.isExcludedByProtocols(e, allowedProtocols)) {
                return true;
            }
        }
        return false;
    }

    /** Shown when a region is selected and some pinned servers are in other regions. */
    @Nullable
    private String regionHint(List<Entry> pinned) {
        String egressRegion = new AppPreferences(this).getString(
                getString(R.string.egressRegionPreference), PsiphonConstants.REGION_CODE_ANY);
        if (TextUtils.isEmpty(egressRegion) || PsiphonConstants.REGION_CODE_ANY.equals(egressRegion)) {
            return null;
        }
        for (Entry e : pinned) {
            if (!TextUtils.isEmpty(e.region) && !egressRegion.equals(e.region)) {
                return getString(R.string.servers_region_hint,
                        RegionListPreference.getRegionName(this, egressRegion));
            }
        }
        return null;
    }

    /** Changes a server's preference; leaving the pinned state offers Undo. */
    private void applyState(Entry e, State newState) {
        if (e.state == newState) {
            return;
        }
        Entry before = e.copy();
        store.setState(e.code, newState);
        reload();
        if (before.state == State.PINNED) {
            showUndo(R.string.servers_snackbar_unpinned, before);
        }
    }

    private void showUndo(int textRes, Entry snapshot) {
        Snackbar snackbar = Snackbar.make(findViewById(R.id.serversRoot), textRes, Snackbar.LENGTH_LONG);
        snackbar.setAction(R.string.servers_undo, v -> {
            store.restore(snapshot);
            reload();
        });
        snackbar.setActionTextColor(ContextCompat.getColor(this, R.color.servers_accent));
        snackbar.show();
    }

    private void showClearHistoryDialog() {
        Map<String, Entry> all = store.loadAll();
        int pinned = ServerHistoryStore.pinned(all).size();
        String message = pinned > 0
                ? getString(R.string.servers_clear_dialog_message)
                : getString(R.string.servers_clear_dialog_message_no_pins);
        message = message + "\n\n" + getString(R.string.servers_clear_dialog_note);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.servers_clear_dialog_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.servers_clear_dialog_confirm, (d, which) -> {
                    store.clearHistory();
                    reload();
                    // The running tunnel still hashes with the old salt and its connected
                    // codes would be dropped: restart it so it picks up the new salt.
                    TunnelServiceInteractor interactor = getTunnelServiceInteractor();
                    if (interactor != null && interactor.isServiceRunning(this)) {
                        interactor.commandTunnelRestart();
                    }
                })
                .create();
        clearDialog = dialog;
        dialog.setOnShowListener(d -> {
            Button clear = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (clear != null) {
                clear.setTextColor(ContextCompat.getColor(this, R.color.servers_danger));
            }
        });
        dialog.show();
    }

    private void showServerSheet(Entry e) {
        if (serverSheet != null) {
            serverSheet.dismiss();
        }
        BottomSheetDialog sheet = new BottomSheetDialog(this, R.style.Theme_Design_BottomSheetDialog);
        serverSheet = sheet;
        View v = LayoutInflater.from(sheet.getContext()).inflate(R.layout.bottom_sheet_server, null);
        sheet.setContentView(v);
        sheet.setOnShowListener(d -> {
            // Keep all actions reachable even when the text wraps onto multiple lines.
            sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
            // Let the sheet's own rounded background show.
            View container = sheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (container != null) {
                container.setBackgroundColor(Color.TRANSPARENT);
            }
        });

        ((ImageView) v.findViewById(R.id.sheetFlag)).setImageResource(ServerUi.flag(e.region));
        ((TextView) v.findViewById(R.id.sheetCode)).setText(ServerUi.code(e.code));
        CharSequence meta = ServerUi.regionAndProtocol(this, e.region, e.protocol, false);
        String time = ServerUi.relativeTime(this, e.lastUsed);
        ((TextView) v.findViewById(R.id.sheetMeta)).setText(TextUtils.isEmpty(time) ? meta
                : getString(R.string.servers_sheet_meta, meta, time));
        TextView excludedNote = v.findViewById(R.id.sheetExcluded);
        if (ServerUi.isExcludedByProtocols(e, allowedProtocols)) {
            excludedNote.setText(getString(R.string.servers_sheet_excluded,
                    getString(R.string.moreOptions),
                    getString(R.string.protocolSelectionPreferenceTitle)));
            excludedNote.setVisibility(View.VISIBLE);
        }

        bindOption(v.findViewById(R.id.sheetOptionPin), R.drawable.ic_server_pin,
                R.string.servers_sheet_pin, R.string.servers_sheet_pin_sub, e.state == State.PINNED,
                () -> {
                    sheet.dismiss();
                    applyState(e, State.PINNED);
                });
        bindOption(v.findViewById(R.id.sheetOptionNone), 0,
                R.string.servers_sheet_none, R.string.servers_sheet_none_sub, e.state == State.NONE,
                () -> {
                    sheet.dismiss();
                    applyState(e, State.NONE);
                });
        bindOption(v.findViewById(R.id.sheetOptionAvoid), R.drawable.ic_server_avoid_outline,
                R.string.servers_sheet_avoid, R.string.servers_sheet_avoid_sub, e.state == State.AVOIDED,
                () -> {
                    sheet.dismiss();
                    applyState(e, State.AVOIDED);
                });
        v.findViewById(R.id.sheetRemove).setOnClickListener(x -> {
            sheet.dismiss();
            Entry snapshot = e.copy();
            store.remove(e.code);
            reload();
            showUndo(R.string.servers_snackbar_removed, snapshot);
        });
        sheet.show();
    }

    private void bindOption(View option, int iconRes, int titleRes, int subRes, boolean selected,
                            Runnable onClick) {
        ImageView icon = option.findViewById(R.id.sheetOptionIcon);
        if (selected) {
            icon.setImageResource(R.drawable.ic_server_check);
            ImageViewCompat.setImageTintList(icon,
                    ContextCompat.getColorStateList(this, R.color.servers_accent));
            option.setBackgroundResource(R.drawable.bg_server_option_selected);
        } else if (iconRes != 0) {
            icon.setImageResource(iconRes);
        } else {
            icon.setImageDrawable(null);
        }
        ((TextView) option.findViewById(R.id.sheetOptionTitle)).setText(titleRes);
        ((TextView) option.findViewById(R.id.sheetOptionSub)).setText(subRes);
        option.setSelected(selected);
        option.setOnClickListener(x -> onClick.run());
    }

    // -----------------------------------------------------------------------------------------
    // List

    private static class Item {
        static final int TYPE_SECTION = 0;
        static final int TYPE_ROW = 1;
        static final int TYPE_HINT = 2;
        static final int TYPE_FOOTER = 3;

        final int type;
        String title;
        String hint;
        Entry entry;

        private Item(int type) {
            this.type = type;
        }

        static Item section(String title, String hint) {
            Item i = new Item(TYPE_SECTION);
            i.title = title;
            i.hint = hint;
            return i;
        }

        static Item row(Entry e) {
            Item i = new Item(TYPE_ROW);
            i.entry = e;
            return i;
        }

        static Item hint(String text) {
            Item i = new Item(TYPE_HINT);
            i.title = text;
            return i;
        }

        static Item footer(String text) {
            Item i = new Item(TYPE_FOOTER);
            i.title = text;
            return i;
        }

        boolean isPinnedRow() {
            return type == TYPE_ROW && entry.state == State.PINNED;
        }
    }

    private class ServersAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final String PAYLOAD_RANK = "rank";
        private final List<Item> items = new ArrayList<>();

        @SuppressLint("NotifyDataSetChanged")
        void setItems(List<Item> newItems) {
            items.clear();
            items.addAll(newItems);
            notifyDataSetChanged();
        }

        Item get(int position) {
            return items.get(position);
        }

        void move(int from, int to) {
            items.add(to, items.remove(from));
            notifyItemMoved(from, to);
            // Keep the rank numbers, card corners and dividers right while
            // dragging, without rebinding whole rows. Every row between the
            // two positions shifts, so refresh the whole range.
            notifyItemRangeChanged(Math.min(from, to), Math.abs(from - to) + 1, PAYLOAD_RANK);
        }

        List<String> pinnedCodesInOrder() {
            List<String> codes = new ArrayList<>();
            for (Item i : items) {
                if (i.isPinnedRow()) {
                    codes.add(i.entry.code);
                }
            }
            return codes;
        }

        @Override
        public int getItemViewType(int position) {
            return items.get(position).type;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == Item.TYPE_SECTION) {
                return new SectionHolder(inflater.inflate(R.layout.item_server_section, parent, false));
            } else if (viewType == Item.TYPE_HINT) {
                return new HintHolder(inflater.inflate(R.layout.item_server_hint, parent, false));
            } else if (viewType == Item.TYPE_FOOTER) {
                return new FooterHolder(inflater.inflate(R.layout.item_server_footer, parent, false));
            }
            return new RowHolder(inflater.inflate(R.layout.item_server_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position,
                                     @NonNull List<Object> payloads) {
            if (payloads.contains(PAYLOAD_RANK) && holder instanceof RowHolder) {
                RowHolder row = (RowHolder) holder;
                row.rank.setText(ServerUi.number(rankOf(position)));
                row.bindCardShape(isFirstInCard(position), isLastInCard(position));
                return;
            }
            onBindViewHolder(holder, position);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Item item = items.get(position);
            if (holder instanceof SectionHolder) {
                ((SectionHolder) holder).bind(item);
            } else if (holder instanceof HintHolder) {
                ((HintHolder) holder).text.setText(item.title);
            } else if (holder instanceof FooterHolder) {
                ((FooterHolder) holder).text.setText(item.title);
            } else {
                RowHolder row = (RowHolder) holder;
                row.bind(item.entry, rankOf(position));
                row.bindCardShape(isFirstInCard(position), isLastInCard(position));
            }
        }

        /** Rows sit in one card per section; anything else (label, hint, footer) breaks it. */
        private boolean isFirstInCard(int position) {
            return position == 0 || items.get(position - 1).type != Item.TYPE_ROW;
        }

        private boolean isLastInCard(int position) {
            return position == items.size() - 1 || items.get(position + 1).type != Item.TYPE_ROW;
        }

        private int rankOf(int position) {
            int rank = 0;
            for (int i = 0; i <= position; i++) {
                if (items.get(i).isPinnedRow()) {
                    rank++;
                }
            }
            return rank;
        }
    }

    private static class SectionHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView hint;

        SectionHolder(View v) {
            super(v);
            title = v.findViewById(R.id.serverSectionTitle);
            hint = v.findViewById(R.id.serverSectionHint);
        }

        void bind(Item item) {
            title.setText(item.title);
            hint.setText(item.hint);
        }
    }

    private static class HintHolder extends RecyclerView.ViewHolder {
        final TextView text;

        HintHolder(View v) {
            super(v);
            text = v.findViewById(R.id.serverHintText);
        }
    }

    private static class FooterHolder extends RecyclerView.ViewHolder {
        final TextView text;

        FooterHolder(View v) {
            super(v);
            text = (TextView) v;
        }
    }

    private class RowHolder extends RecyclerView.ViewHolder {
        final View content;
        final View divider;
        final View handle;
        final TextView rank;
        final ImageView flag;
        final TextView code;
        /** Status chip: "Unavailable" or "Not in your protocols". */
        final TextView status;
        final TextView time;
        final TextView meta;
        final ImageView pin;
        Entry entry;
        boolean cardFirst;
        boolean cardLast;

        @SuppressLint("ClickableViewAccessibility")
        RowHolder(View v) {
            super(v);
            content = v.findViewById(R.id.serverRowContent);
            divider = v.findViewById(R.id.serverDivider);
            handle = v.findViewById(R.id.serverDragHandle);
            rank = v.findViewById(R.id.serverRank);
            flag = v.findViewById(R.id.serverFlag);
            code = v.findViewById(R.id.serverCode);
            status = v.findViewById(R.id.serverUnavailable);
            time = v.findViewById(R.id.serverTime);
            meta = v.findViewById(R.id.serverMeta);
            pin = v.findViewById(R.id.serverPinButton);

            handle.setOnTouchListener((view, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                        && entry != null && entry.state == State.PINNED) {
                    itemTouchHelper.startDrag(this);
                }
                return false;
            });
            v.setOnClickListener(x -> {
                if (entry != null) {
                    showServerSheet(entry);
                }
            });
            pin.setOnClickListener(x -> {
                if (entry == null) {
                    return;
                }
                switch (entry.state) {
                    case PINNED:
                        applyState(entry, State.NONE);
                        break;
                    case NONE:
                        applyState(entry, State.PINNED);
                        break;
                    default:
                        showServerSheet(entry);
                        break;
                }
            });
        }

        void bind(Entry e, int rankNumber) {
            entry = e;
            Context c = itemView.getContext();
            boolean isPinned = e.state == State.PINNED;
            boolean isAvoided = e.state == State.AVOIDED;

            ViewCompat.setPaddingRelative(content, ServerUi.dp(c, isPinned ? 4 : 16),
                    content.getPaddingTop(), ViewCompat.getPaddingEnd(content), content.getPaddingBottom());
            handle.setVisibility(isPinned ? View.VISIBLE : View.GONE);
            rank.setVisibility(isPinned ? View.VISIBLE : View.GONE);
            rank.setText(ServerUi.number(rankNumber));

            flag.setImageResource(ServerUi.flag(e.region));
            code.setText(ServerUi.code(e.code));
            // One status chip: Unavailable (pinned but gone) wins over Excluded.
            boolean showUnavailable = isPinned && e.unavailable;
            boolean showExcluded = !showUnavailable
                    && ServerUi.isExcludedByProtocols(e, allowedProtocols);
            if (showUnavailable) {
                status.setText(R.string.servers_unavailable);
                status.setTextColor(ContextCompat.getColor(c, R.color.servers_warn));
                status.setBackgroundResource(R.drawable.bg_server_chip);
                status.setVisibility(View.VISIBLE);
            } else if (showExcluded) {
                status.setText(R.string.servers_excluded);
                status.setTextColor(ContextCompat.getColor(c, R.color.servers_text2));
                status.setBackgroundResource(R.drawable.bg_server_chip_muted);
                status.setVisibility(View.VISIBLE);
            } else {
                status.setVisibility(View.GONE);
            }
            float alpha = showUnavailable || showExcluded ? 0.45f : isAvoided ? 0.5f : 1f;
            flag.setAlpha(alpha);
            code.setAlpha(alpha);
            // Excluded rows dim fully: the tunnel won't try them at all.
            float textAlpha = showExcluded ? 0.6f : 1f;
            time.setAlpha(textAlpha);
            meta.setAlpha(textAlpha);

            time.setText(ServerUi.relativeTime(c, e.lastUsed));
            meta.setText(ServerUi.regionAndProtocol(c, e.region, e.protocol, !isAvoided));

            int iconRes;
            int colorRes;
            int descRes;
            if (isPinned) {
                iconRes = R.drawable.ic_server_pin;
                colorRes = R.color.servers_accent;
                descRes = R.string.servers_unpin_desc;
            } else if (isAvoided) {
                iconRes = R.drawable.ic_server_avoid;
                colorRes = R.color.servers_text2;
                descRes = R.string.servers_avoided_desc;
            } else {
                iconRes = R.drawable.ic_server_pin_outline;
                colorRes = R.color.servers_text2;
                descRes = R.string.servers_pin_desc;
            }
            pin.setImageResource(iconRes);
            ImageViewCompat.setImageTintList(pin, ContextCompat.getColorStateList(c, colorRes));
            pin.setContentDescription(c.getString(descRes));
        }

        void bindCardShape(boolean first, boolean last) {
            cardFirst = first;
            cardLast = last;
            if (this == dragHolder) {
                return;
            }
            ViewCompat.setBackground(itemView, cardRowBackground(itemView.getContext(), first, last));
            divider.setVisibility(first ? View.GONE : View.VISIBLE);
        }

        void setLifted(boolean lifted) {
            if (lifted) {
                itemView.setBackgroundResource(R.drawable.bg_server_dragging);
                divider.setVisibility(View.GONE);
                ViewCompat.setElevation(itemView, ServerUi.dp(itemView.getContext(), 6));
            } else {
                ViewCompat.setElevation(itemView, 0);
                ViewCompat.setBackground(itemView, cardRowBackground(itemView.getContext(), cardFirst, cardLast));
                divider.setVisibility(cardFirst ? View.GONE : View.VISIBLE);
            }
        }
    }

    private class DragCallback extends ItemTouchHelper.Callback {
        @Override
        public boolean isLongPressDragEnabled() {
            return false;
        }

        @Override
        public boolean isItemViewSwipeEnabled() {
            return false;
        }

        @Override
        public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder holder) {
            int pos = holder.getAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || !adapter.get(pos).isPinnedRow()) {
                return 0;
            }
            return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public boolean canDropOver(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder current,
                                   @NonNull RecyclerView.ViewHolder target) {
            int pos = target.getAdapterPosition();
            return pos != RecyclerView.NO_POSITION && adapter.get(pos).isPinnedRow();
        }

        @Override
        public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder from,
                              @NonNull RecyclerView.ViewHolder to) {
            int a = from.getAdapterPosition();
            int b = to.getAdapterPosition();
            if (a == RecyclerView.NO_POSITION || b == RecyclerView.NO_POSITION
                    || !adapter.get(a).isPinnedRow() || !adapter.get(b).isPinnedRow()) {
                return false;
            }
            adapter.move(a, b);
            return true;
        }

        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
        }

        @Override
        public void onSelectedChanged(@Nullable RecyclerView.ViewHolder holder, int actionState) {
            super.onSelectedChanged(holder, actionState);
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && holder instanceof RowHolder) {
                dragging = true;
                dragHolder = (RowHolder) holder;
                dragHolder.setLifted(true);
            }
        }

        @Override
        public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder holder) {
            super.clearView(recyclerView, holder);
            if (holder == dragHolder) {
                dragHolder = null;
            }
            if (holder instanceof RowHolder) {
                RowHolder row = (RowHolder) holder;
                int pos = row.getAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) {
                    row.cardFirst = adapter.isFirstInCard(pos);
                    row.cardLast = adapter.isLastInCard(pos);
                }
                row.setLifted(false);
            }
            // Not during this layout pass: reload() calls notifyDataSetChanged().
            recyclerView.post(() -> {
                dragging = false;
                store.setPinOrder(adapter.pinnedCodesInOrder());
                reload();
            });
        }
    }
}
