package com.cfks.traeplus;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AccountAdapter extends RecyclerView.Adapter<AccountAdapter.VH> {

    public interface Listener {
        void onSelectionChanged();

        void onUse(Account account);

        void onBind(Account account);

        void onRename(Account account);

        void onDelete(Account account);
    }

    private final Context ctx;
    private final Listener listener;
    private final List<Account> items = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();

    public AccountAdapter(Context ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
    }

    public void setItems(List<Account> list) {
        items.clear();
        items.addAll(list);
        Set<String> alive = new HashSet<>();
        for (Account a : items) {
            alive.add(a.id);
        }
        selected.retainAll(alive);
        notifyDataSetChanged();
    }

    public void notifyAccount(Account a) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id != null && items.get(i).id.equals(a.id)) {
                notifyItemChanged(i);
                return;
            }
        }
    }

    public int selectedCount() {
        return selected.size();
    }

    public boolean allSelected() {
        return !items.isEmpty() && selected.size() == items.size();
    }

    public List<Account> selectedAccounts() {
        List<Account> out = new ArrayList<>();
        for (Account a : items) {
            if (selected.contains(a.id)) {
                out.add(a);
            }
        }
        return out;
    }

    public void selectAll(boolean select) {
        selected.clear();
        if (select) {
            for (Account a : items) {
                selected.add(a.id);
            }
        }
        notifyDataSetChanged();
        listener.onSelectionChanged();
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
        listener.onSelectionChanged();
    }

    private void toggle(Account a) {
        if (selected.contains(a.id)) {
            selected.remove(a.id);
        } else {
            selected.add(a.id);
        }
        int idx = items.indexOf(a);
        if (idx >= 0) {
            notifyItemChanged(idx);
        }
        listener.onSelectionChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(ctx).inflate(R.layout.item_account, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Account a = items.get(position);
        h.name.setText(a.displayName());
        h.credits.setText(a.creditsText());
        h.check.setChecked(selected.contains(a.id));
        h.itemView.setBackgroundResource(selected.contains(a.id)
                ? R.drawable.bg_item_selected : R.drawable.bg_item);
        AvatarLoader.load(a.avatarUrl, h.avatar);

        String status = a.statusText();
        if (status.isEmpty()) {
            h.status.setVisibility(View.GONE);
        } else {
            h.status.setVisibility(View.VISIBLE);
            h.status.setText(status);
            int color;
            if (a.pending != null && !a.pending.isEmpty()) {
                color = R.color.primary;
            } else if (!a.hasBound() && a.lastError != null && !a.lastError.isEmpty()) {
                color = R.color.danger;
            } else if (a.hasBound() && a.boundTestOk) {
                color = R.color.success;
            } else if (a.hasBound()) {
                color = R.color.warning;
            } else if ((a.lastCheckinDate != null && a.lastCheckinDate.equals(Utils.dateToday()))
                    || a.isStudent) {
                color = R.color.success;
            } else {
                color = R.color.muted;
            }
            h.status.setTextColor(ContextCompat.getColor(ctx, color));
        }

        // 点击账号项 = 直接使用；长按 = 选中/取消选中
        h.itemView.setOnClickListener(v -> listener.onUse(a));
        h.itemView.setOnLongClickListener(v -> {
            toggle(a);
            return true;
        });
        h.btnBind.setOnClickListener(v -> listener.onBind(a));
        h.btnRename.setOnClickListener(v -> listener.onRename(a));
        h.btnDelete.setOnClickListener(v -> listener.onDelete(a));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final CheckBox check;
        final ImageView avatar;
        final TextView name;
        final TextView credits;
        final TextView status;
        final TextView btnBind;
        final TextView btnRename;
        final TextView btnDelete;

        VH(@NonNull View itemView) {
            super(itemView);
            check = itemView.findViewById(R.id.check);
            avatar = itemView.findViewById(R.id.avatar);
            name = itemView.findViewById(R.id.name);
            credits = itemView.findViewById(R.id.credits);
            status = itemView.findViewById(R.id.status);
            btnBind = itemView.findViewById(R.id.btnBind);
            btnRename = itemView.findViewById(R.id.btnRename);
            btnDelete = itemView.findViewById(R.id.btnDelete);
        }
    }
}
