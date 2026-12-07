package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import androidx.core.content.ContextCompat;

public class ModMenuAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int VIEW_TYPE_GROUP = 0;
    private static final int VIEW_TYPE_MOD = 1;

    private final List<MenuItem> items = new ArrayList<>();
    private final Map<String, Boolean> toggleStates = new HashMap<>();
    private final Map<String, Boolean> favoriteStates = new HashMap<>();
    private OnModActionListener listener;

    public interface OnModActionListener {
        void onToggle(UnifiedMod mod, boolean enabled);
        void onConfig(UnifiedMod mod);
        void onFavoriteChanged(UnifiedMod mod, boolean favorite);
    }

    public void setOnModActionListener(OnModActionListener listener) {
        this.listener = listener;
    }

    public void updateMods(List<UnifiedMod> mods, Set<String> favoriteKeys) {
        items.clear();
        String lastGroupId = null;
        for (UnifiedMod mod : mods) {
            if (!mod.getGroupId().equals(lastGroupId)) {
                items.add(MenuItem.group(mod.getGroupId(), mod.getGroupName()));
                lastGroupId = mod.getGroupId();
            }
            items.add(MenuItem.mod(mod));
            toggleStates.put(mod.getStableKey(), mod.isEnabled());
            favoriteStates.put(mod.getStableKey(),
                favoriteKeys != null && favoriteKeys.contains(mod.getStableKey()));
        }
        notifyDataSetChanged();
    }

    public boolean isGroupHeader(int position) {
        return position >= 0 && position < items.size() && items.get(position).isGroup();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == VIEW_TYPE_GROUP) {
            TextView title = new TextView(parent.getContext());
            float density = parent.getResources().getDisplayMetrics().density;
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (28 * density));
            params.setMargins((int) (8 * density), (int) (6 * density),
                (int) (8 * density), 0);
            title.setLayoutParams(params);
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setPadding((int) (6 * density), 0, (int) (6 * density), 0);
            title.setTextColor(ContextCompat.getColor(parent.getContext(), R.color.overlay_accent));
            title.setTextSize(10);
            title.setTypeface(null, Typeface.BOLD);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            return new GroupViewHolder(title);
        }

        View v = LayoutInflater.from(parent.getContext())
            .inflate(R.layout.item_mod_menu_card, parent, false);
        return new ModViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        MenuItem item = items.get(position);
        if (item.isGroup()) {
            ((GroupViewHolder) holder).title.setText(item.groupName);
            return;
        }

        ModViewHolder modHolder = (ModViewHolder) holder;
        UnifiedMod mod = item.mod;

        modHolder.name.setText(mod.getName());
        String description = mod.getDescription();
        if (description == null || description.trim().isEmpty()) {
            modHolder.description.setVisibility(View.GONE);
        } else {
            modHolder.description.setVisibility(View.VISIBLE);
            modHolder.description.setText(description.trim());
        }

        if (mod.getSource() == UnifiedMod.Source.INBUILT) {
            modHolder.icon.setImageResource(ModIconHelper.getModIcon(mod.getId()));
            modHolder.icon.setImageTintList(null);
            modHolder.icon.setColorFilter(null);
        } else {
            modHolder.icon.setImageResource(R.drawable.ic_modules);
            modHolder.icon.setImageTintList(null);
            modHolder.icon.setColorFilter(null);
        }

        boolean isEnabled = toggleStates.getOrDefault(mod.getStableKey(), false);
        updateStatusView(modHolder, isEnabled);
        updateFavoriteView(modHolder, favoriteStates.getOrDefault(mod.getStableKey(), false));

        View.OnClickListener toggleClick = v -> {
            boolean newState = !toggleStates.getOrDefault(mod.getStableKey(), false);
            toggleStates.put(mod.getStableKey(), newState);
            updateStatusView(modHolder, newState);
            if (listener != null) {
                listener.onToggle(mod, newState);
            }
        };

        modHolder.itemView.setOnClickListener(toggleClick);
        modHolder.statusText.setOnClickListener(toggleClick);
        modHolder.icon.setOnClickListener(toggleClick);

        modHolder.favoriteBtn.setOnClickListener(v -> {
            boolean favorite = !favoriteStates.getOrDefault(mod.getStableKey(), false);
            favoriteStates.put(mod.getStableKey(), favorite);
            updateFavoriteView(modHolder, favorite);
            if (listener != null) {
                listener.onFavoriteChanged(mod, favorite);
            }
        });

        if (mod.hasConfig()) {
            modHolder.configBtn.setVisibility(View.VISIBLE);
            modHolder.configBtn.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onConfig(mod);
                }
            });
        } else {
            modHolder.configBtn.setVisibility(View.GONE);
        }

        updateCardState(modHolder, isEnabled);
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).isGroup() ? VIEW_TYPE_GROUP : VIEW_TYPE_MOD;
    }

    private void updateFavoriteView(ModViewHolder holder, boolean favorite) {
        int color = favorite ? 0xFFE3B15C : 0xFF859A82;
        holder.favoriteBtn.setImageTintList(ColorStateList.valueOf(color));
        holder.favoriteBtn.setAlpha(favorite ? 1f : 0.9f);
        holder.favoriteBtn.setContentDescription(holder.favoriteBtn.getContext().getString(
            favorite ? R.string.mod_menu_unfavorite : R.string.mod_menu_favorite));
    }

    private void updateStatusView(ModViewHolder holder, boolean enabled) {
        int accent = ContextCompat.getColor(holder.statusText.getContext(), R.color.overlay_accent);

        if (enabled) {
            holder.statusText.setText(R.string.mod_status_enabled);
            holder.statusText.setTextColor(ContextCompat.getColor(holder.statusText.getContext(), R.color.overlay_on_accent));
            holder.statusText.setBackgroundResource(R.drawable.bg_mod_status_enabled);
        } else {
            holder.statusText.setText(R.string.mod_status_disabled);
            holder.statusText.setTextColor(0xFF9BB097);
            holder.statusText.setBackgroundResource(R.drawable.bg_mod_status_disabled);
            holder.statusText.getBackground().setTintList(null);
        }
        updateCardState(holder, enabled);
    }

    private void updateCardState(ModViewHolder holder, boolean enabled) {
        holder.itemView.setAlpha(1f);
        if (holder.accentBar != null) holder.accentBar.setVisibility(enabled ? View.VISIBLE : View.GONE);
        holder.icon.setAlpha(enabled ? 1f : 0.8f);
        holder.name.setTextColor(enabled ? 0xFFF1F7EC : 0xFFD3E2CC);
        
        if (holder.itemView instanceof androidx.cardview.widget.CardView) {
            androidx.cardview.widget.CardView cv = (androidx.cardview.widget.CardView) holder.itemView;
            
            if (enabled) {
                cv.setCardBackgroundColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.overlay_card_on));
                cv.setCardElevation(4f);
            } else {
                cv.setCardBackgroundColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.overlay_card));
                cv.setCardElevation(2f);
            }
        }
    }


    @Override
    public int getItemCount() {
        return items.size();
    }

    private static class MenuItem {
        final String groupId;
        final String groupName;
        final UnifiedMod mod;

        private MenuItem(String groupId, String groupName, UnifiedMod mod) {
            this.groupId = groupId;
            this.groupName = groupName;
            this.mod = mod;
        }

        static MenuItem group(String groupId, String groupName) {
            return new MenuItem(groupId, groupName, null);
        }

        static MenuItem mod(UnifiedMod mod) {
            return new MenuItem(null, null, mod);
        }

        boolean isGroup() {
            return mod == null;
        }
    }

    static class GroupViewHolder extends RecyclerView.ViewHolder {
        TextView title;

        GroupViewHolder(View itemView) {
            super(itemView);
            title = (TextView) itemView;
        }
    }

    static class ModViewHolder extends RecyclerView.ViewHolder {
        ImageView icon;
        TextView name;
        TextView description;
        TextView statusText;
        View accentBar;
        ImageButton favoriteBtn;
        ImageButton configBtn;

        ModViewHolder(View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.mod_card_icon);
            name = itemView.findViewById(R.id.mod_card_name);
            description = itemView.findViewById(R.id.mod_card_description);
            statusText = itemView.findViewById(R.id.mod_card_status);
            accentBar = itemView.findViewById(R.id.mod_card_accent);
            favoriteBtn = itemView.findViewById(R.id.mod_card_favorite);
            configBtn = itemView.findViewById(R.id.mod_card_config);
        }
    }
}
