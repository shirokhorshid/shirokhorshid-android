package com.psiphon3.psiphonlibrary;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;

import com.psiphon3.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Full-screen "Connection protocol" page opened from More options.
 *
 * The groups (Auto, Direct, CDN fronting, Conduit) are presets of the protocol list and
 * "Custom" is the user's own list. A collapsed advanced section shows the individual
 * protocols ticked for the current choice; changing any tick switches to Custom.
 *
 * Reads and writes the same "more options" SharedPreferences as
 * MoreOptionsPreferenceActivity, which OptionsTabFragment imports into Tray on return.
 */
public class ProtocolSelectionFragment extends PreferenceFragmentCompat {
    private static final String STATE_EXPANDED = "protocolSelectionExpanded";
    private static final String[] PRESET_VALUES = {"auto", "direct", "cdn_fronting", "conduit"};

    private SharedPreferences mPrefs;
    private String mSelection;
    private List<String> mCustomProtocols;
    private boolean mExpanded;
    private CharSequence mPreviousTitle;

    private final Map<String, RadioButtonPreference> mRadios = new HashMap<>();
    private final Map<String, CheckBoxPreference> mCheckBoxes = new HashMap<>();
    private final Map<CustomTunnelProtocols.Family, CheckBoxPreference> mGroupCheckBoxes = new HashMap<>();
    // Group headers and protocol rows, shown only while the advanced section is expanded.
    private final List<Preference> mAdvancedRows = new ArrayList<>();
    private Preference mToggle;
    private Preference mNote;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        getPreferenceManager().setSharedPreferencesName(getString(R.string.moreOptionsPreferencesName));
        mPrefs = getPreferenceManager().getSharedPreferences();

        mSelection = mPrefs.getString(getString(R.string.protocolSelectionPreference), "auto");
        mCustomProtocols = CustomTunnelProtocols.parse(
                mPrefs.getString(getString(R.string.customTunnelProtocolsPreference), ""));
        if (CustomTunnelProtocols.SELECTION_CUSTOM.equals(mSelection) && mCustomProtocols.isEmpty()) {
            // The tunnel treats an empty custom list as Auto; show it that way too.
            mSelection = "auto";
        }
        mExpanded = savedInstanceState != null
                ? savedInstanceState.getBoolean(STATE_EXPANDED)
                : CustomTunnelProtocols.SELECTION_CUSTOM.equals(mSelection);

        Context context = getPreferenceManager().getContext();
        PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        setPreferenceScreen(screen);

        PreferenceCategory presets = new PreferenceCategory(context);
        presets.setTitle(R.string.protocolPresetsCategoryTitle);
        presets.setIconSpaceReserved(false);
        screen.addPreference(presets);

        String[] entries = {
                getString(R.string.protocol_auto),
                getString(R.string.protocol_direct),
                getString(R.string.protocol_cdn_fronting),
                getString(R.string.protocol_conduit),
        };
        String[] summaries = {
                getString(R.string.protocolSelectionSummaryAuto),
                getString(R.string.protocolSelectionSummaryDirect),
                getString(R.string.protocolSelectionSummaryCdnFronting),
                getString(R.string.protocolSelectionSummaryConduit),
        };
        for (int i = 0; i < PRESET_VALUES.length; i++) {
            addRadio(presets, PRESET_VALUES[i], entries[i], summaries[i]);
        }
        addRadio(presets, CustomTunnelProtocols.SELECTION_CUSTOM,
                getString(R.string.protocol_custom), null);

        mToggle = new Preference(context);
        mToggle.setPersistent(false);
        mToggle.setIconSpaceReserved(false);
        mToggle.setSummary(R.string.customProtocolsToggleSummary);
        mToggle.setOnPreferenceClickListener(preference -> {
            mExpanded = !mExpanded;
            refresh();
            return true;
        });
        screen.addPreference(mToggle);

        mNote = new Preference(context);
        mNote.setPersistent(false);
        mNote.setSelectable(false);
        mNote.setIconSpaceReserved(false);
        screen.addPreference(mNote);

        // Group headers are emphasised with weight, not colour: gold is for controls only.
        int headerColor = ContextCompat.getColor(context, R.color.home_text);
        for (CustomTunnelProtocols.Family family : CustomTunnelProtocols.FAMILIES) {
            // Header row that ticks or clears the whole group; styled like a category title.
            SpannableString headerTitle = new SpannableString(getString(family.titleRes));
            headerTitle.setSpan(new StyleSpan(Typeface.BOLD), 0, headerTitle.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            headerTitle.setSpan(new ForegroundColorSpan(headerColor), 0, headerTitle.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            CheckBoxPreference groupBox = new ProtocolRow(context, false);
            groupBox.setPersistent(false);
            groupBox.setIconSpaceReserved(false);
            groupBox.setTitle(headerTitle);
            groupBox.setOnPreferenceChangeListener((preference, newValue) -> {
                onGroupToggled(family, (Boolean) newValue);
                // refresh() sets the real state.
                return false;
            });
            screen.addPreference(groupBox);
            mAdvancedRows.add(groupBox);
            mGroupCheckBoxes.put(family, groupBox);
            for (String protocol : family.protocols) {
                CheckBoxPreference checkBox = new ProtocolRow(context, true);
                checkBox.setPersistent(false);
                checkBox.setIconSpaceReserved(false);
                int nameRes = CustomTunnelProtocols.friendlyNameRes(protocol);
                if (nameRes != 0) {
                    checkBox.setTitle(nameRes);
                    // The real ID, as it appears in logs.
                    checkBox.setSummary(protocol);
                } else {
                    checkBox.setTitle(protocol);
                }
                checkBox.setOnPreferenceChangeListener((preference, newValue) -> {
                    onProtocolToggled(protocol, (Boolean) newValue);
                    // refresh() sets the real state.
                    return false;
                });
                screen.addPreference(checkBox);
                mAdvancedRows.add(checkBox);
                mCheckBoxes.put(protocol, checkBox);
            }
        }

        refresh();
    }

    private void addRadio(PreferenceCategory parent, String value, String title, String summary) {
        RadioButtonPreference radio = new RadioButtonPreference(parent.getContext());
        radio.setPersistent(false);
        radio.setIconSpaceReserved(false);
        radio.setTitle(title);
        if (summary != null) {
            radio.setSummary(summary);
        }
        radio.setOnPreferenceChangeListener((preference, newValue) -> {
            onSelectionChosen(value);
            // refresh() sets the real state.
            return false;
        });
        parent.addPreference(radio);
        mRadios.put(value, radio);
    }

    private void onSelectionChosen(String value) {
        if (CustomTunnelProtocols.SELECTION_CUSTOM.equals(value) && mCustomProtocols.isEmpty()) {
            // No earlier custom list: start from what the current choice uses.
            mCustomProtocols = CustomTunnelProtocols.protocolsFor(mSelection, mCustomProtocols);
            mExpanded = true;
        }
        mSelection = value;
        save();
        refresh();
    }

    private void onProtocolToggled(String protocol, boolean checked) {
        setProtocolsChecked(Collections.singletonList(protocol), checked);
    }

    private void onGroupToggled(CustomTunnelProtocols.Family family, boolean checked) {
        setProtocolsChecked(Arrays.asList(family.protocols), checked);
    }

    private void setProtocolsChecked(List<String> protocols, boolean checked) {
        Set<String> chosen = new LinkedHashSet<>(
                CustomTunnelProtocols.protocolsFor(mSelection, mCustomProtocols));
        if (checked) {
            chosen.addAll(protocols);
        } else {
            chosen.removeAll(protocols);
        }
        if (chosen.isEmpty()) {
            Toast.makeText(requireContext(), R.string.customProtocolsKeepOne, Toast.LENGTH_SHORT).show();
            return;
        }
        mCustomProtocols = CustomTunnelProtocols.parse(CustomTunnelProtocols.serialize(chosen));
        mSelection = CustomTunnelProtocols.SELECTION_CUSTOM;
        save();
        refresh();
    }

    private void save() {
        // The custom list is kept while a preset is chosen, so going back to Custom restores it.
        mPrefs.edit()
                .putString(getString(R.string.protocolSelectionPreference), mSelection)
                .putString(getString(R.string.customTunnelProtocolsPreference),
                        CustomTunnelProtocols.serialize(mCustomProtocols))
                .apply();
    }

    private void refresh() {
        for (Map.Entry<String, RadioButtonPreference> entry : mRadios.entrySet()) {
            entry.getValue().setChecked(entry.getKey().equals(mSelection));
        }
        RadioButtonPreference customRadio = mRadios.get(CustomTunnelProtocols.SELECTION_CUSTOM);
        if (customRadio != null) {
            if (mCustomProtocols.isEmpty()) {
                customRadio.setSummary(R.string.protocolSelectionSummaryCustom);
            } else {
                customRadio.setSummary(getResources().getQuantityString(
                        R.plurals.protocolSelectionSummaryCustomCount,
                        mCustomProtocols.size(), mCustomProtocols.size()));
            }
        }

        mToggle.setTitle(mExpanded ? R.string.customProtocolsHide : R.string.customProtocolsShow);
        mNote.setVisible(mExpanded);
        mNote.setSummary("auto".equals(mSelection)
                ? R.string.customProtocolsAutoNote
                : R.string.customProtocolsWarning);
        for (Preference row : mAdvancedRows) {
            row.setVisible(mExpanded);
        }

        List<String> shown = CustomTunnelProtocols.protocolsFor(mSelection, mCustomProtocols);
        for (Map.Entry<String, CheckBoxPreference> entry : mCheckBoxes.entrySet()) {
            entry.getValue().setChecked(shown.contains(entry.getKey()));
        }
        for (Map.Entry<CustomTunnelProtocols.Family, CheckBoxPreference> entry : mGroupCheckBoxes.entrySet()) {
            String[] groupProtocols = entry.getKey().protocols;
            int ticked = 0;
            for (String p : groupProtocols) {
                if (shown.contains(p)) {
                    ticked++;
                }
            }
            entry.getValue().setChecked(ticked == groupProtocols.length);
            entry.getValue().setSummary(getString(R.string.customProtocolsGroupCount,
                    ticked, groupProtocols.length));
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        PsiphonPreferenceFragmentCompat.applySettingsStyle(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        mPreviousTitle = requireActivity().getTitle();
        requireActivity().setTitle(R.string.protocolSelectionPreferenceTitle);
    }

    @Override
    public void onPause() {
        super.onPause();
        if (mPreviousTitle != null) {
            requireActivity().setTitle(mPreviousTitle);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_EXPANDED, mExpanded);
    }

    /**
     * Checkbox row for the advanced list. Protocol rows are compact and indented under
     * their group's header row, so a group reads as one block. Every value is set on
     * each bind because RecyclerView reuses the views between headers and protocols.
     */
    private static final class ProtocolRow extends CheckBoxPreference {
        private final boolean mCompact;

        ProtocolRow(Context context, boolean compact) {
            super(context);
            mCompact = compact;
        }

        @Override
        public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            float density = getContext().getResources().getDisplayMetrics().density;
            View item = holder.itemView;
            // Rows normally start at 16dp; protocol rows sit one step further in.
            int start = Math.round((mCompact ? 32 : 16) * density);
            item.setPaddingRelative(start, 0, item.getPaddingEnd(), 0);
            item.setMinimumHeight(Math.round((mCompact ? 40 : 56) * density));
            TextView title = (TextView) holder.findViewById(android.R.id.title);
            if (title != null) {
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, mCompact ? 15 : 16);
                // Long protocol names wrap instead of being cut off.
                title.setSingleLine(false);
                title.setMaxLines(2);
                TextView summary = (TextView) holder.findViewById(android.R.id.summary);
                if (summary != null) {
                    summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, mCompact ? 12 : 14);
                    // Latin protocol IDs still line up with the title in Persian.
                    summary.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
                }
                // The title block carries the row's 16dp top and bottom padding.
                View textFrame = (View) title.getParent();
                int vertical = Math.round((mCompact ? 6 : 14) * density);
                textFrame.setPadding(textFrame.getPaddingLeft(), vertical,
                        textFrame.getPaddingRight(), vertical);
            }
        }
    }
}
