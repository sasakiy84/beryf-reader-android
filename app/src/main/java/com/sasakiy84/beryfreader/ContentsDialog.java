package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

final class ContentsDialog {
    private ContentsDialog() {}

    static void show(Context context, List<ContentsEntry> entries, Consumer<ContentsEntry> jump) {
        var rows = new ArrayAdapter<ContentsEntry>(context, android.R.layout.simple_list_item_1, entries) {
            @Override public boolean areAllItemsEnabled() {
                return false;
            }

            @Override public boolean isEnabled(int position) {
                return entries.get(position).hasDestination();
            }

            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = recycled instanceof TextView text ? text : text(context, "", 16, INK);
                ContentsEntry entry = entries.get(position);
                int indent = Math.min(entry.depth(), 5) * 16;
                row.setText(entry.title().strip());
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPaddingRelative(dp(context, 24 + indent), dp(context, 8), dp(context, 24), dp(context, 8));
                row.setMinHeight(dp(context, 48));
                row.setAccessibilityHeading(!entry.hasDestination());
                return row;
            }
        };
        new AlertDialog.Builder(context).setTitle("目次")
                .setAdapter(rows, (dialog, position) -> jump.accept(entries.get(position))).show();
    }
}
