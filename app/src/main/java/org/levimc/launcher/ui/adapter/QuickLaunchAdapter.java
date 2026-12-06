package org.levimc.launcher.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.util.PersonalizationManager;

import java.util.ArrayList;
import java.util.List;

public class QuickLaunchAdapter extends RecyclerView.Adapter<QuickLaunchAdapter.ViewHolder> {

    public enum ActionType {
        HOW_TO_PLAY,
        SERVERS_TAB,
        PROFILE_SCREEN,
        STORE_HOME,
        MINECOIN_OFFERS,
        MARKETPLACE_PASS,
        CONNECT_SERVER,
        ADD_SERVER,
        REALM_INVITE,
        LOAD_WORLD,
        SLASH_COMMAND,
        CUSTOM_URI
    }

    public static class QuickLaunchItem {
        public final String title;
        public final String description;
        public final ActionType actionType;

        public QuickLaunchItem(String title, String description, ActionType actionType) {
            this.title = title;
            this.description = description;
            this.actionType = actionType;
        }
    }

    public interface OnActionClickListener {
        void onActionClick(ActionType actionType);
    }

    private List<QuickLaunchItem> items = new ArrayList<>();
    private OnActionClickListener listener;

    /** One distinct line glyph per action, so tiles are recognisable at a glance. */
    @DrawableRes
    static int iconFor(ActionType type) {
        switch (type) {
            case HOW_TO_PLAY:       return R.drawable.ic_ql_help;
            case SERVERS_TAB:       return R.drawable.ic_ql_server;
            case PROFILE_SCREEN:    return R.drawable.ic_ql_profile;
            case STORE_HOME:        return R.drawable.ic_ql_store;
            case MINECOIN_OFFERS:   return R.drawable.ic_ql_coin;
            case MARKETPLACE_PASS:  return R.drawable.ic_ql_pass;
            case CONNECT_SERVER:    return R.drawable.ic_ql_connect;
            case ADD_SERVER:        return R.drawable.ic_ql_add;
            case REALM_INVITE:      return R.drawable.ic_ql_realm;
            case LOAD_WORLD:        return R.drawable.ic_ql_world;
            case SLASH_COMMAND:     return R.drawable.ic_ql_command;
            case CUSTOM_URI:
            default:                return R.drawable.ic_ql_uri;
        }
    }

    public void setOnActionClickListener(OnActionClickListener listener) {
        this.listener = listener;
    }

    public void updateItems(List<QuickLaunchItem> newItems) {
        this.items = newItems != null ? newItems : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_quick_launch, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        QuickLaunchItem item = items.get(position);
        holder.bind(item);

        // Tiles are bound after the activity-level accent pass ran, so repaint each one.
        PersonalizationManager pm = new PersonalizationManager(holder.itemView.getContext());
        pm.applyAccentToView(holder.itemView, holder.itemView.getContext());
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        private final TextView titleText;
        private final TextView descriptionText;
        private final ImageView iconView;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            titleText = itemView.findViewById(R.id.title_text);
            descriptionText = itemView.findViewById(R.id.description_text);
            iconView = itemView.findViewById(R.id.qa_icon);
            DynamicAnim.applyPressScale(itemView, 0.97f);
        }

        void bind(QuickLaunchItem item) {
            titleText.setText(item.title);
            descriptionText.setText(item.description);
            iconView.setImageResource(iconFor(item.actionType));

            itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onActionClick(item.actionType);
                }
            });
        }
    }
}
