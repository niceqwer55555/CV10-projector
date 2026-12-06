// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

final class ControlPointEditor {
    private final Activity activity;
    private final Dialog dialog;
    private final ControlPointDraft draft;
    private final Consumer<ControlPointCalibration.Preview> preview;
    private final LinearLayout grid;
    private final TextView selection;
    private final Button grid3, grid5, undo;
    private Button[] points;
    private int point;
    private int pointer = -1;
    private float startX, startY;
    private ControlPointCalibration dragOrigin;

    ControlPointEditor(Activity activity, ControlPointCalibration starting,
                       Consumer<ControlPointCalibration.Preview> preview,
                       Consumer<ControlPointCalibration> save,
                       Consumer<ControlPointCalibration> export, Runnable close) {
        this.activity = activity;
        this.preview = preview;
        draft = new ControlPointDraft(starting);
        point = starting.center();
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        dialog.setOnDismissListener(d -> close.run());

        LinearLayout content = stack();
        content.setBackgroundColor(activity.getColor(R.color.projector_background));
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            int[] bars = ApiCompat.systemBarInsets(insets);
            view.setPadding(bars[0] + dp(16), bars[1] + dp(8), bars[2] + dp(16), bars[3] + dp(8));
            return insets;
        });
        TextView title = text("控制点补偿", 22, R.color.projector_text);
        title.setAccessibilityHeading(true);
        row(content, title, button("关闭", dialog::dismiss));

        LinearLayout upper = stack();
        content.addView(upper, new LinearLayout.LayoutParams(-1, 0, 1));
        grid3 = button("3×3", () -> resize(3));
        grid5 = button("5×5", () -> resize(5));
        undo = button("撤回", this::undo);
        row(upper, grid3, grid5, undo);
        TextView hint = text("点选位置。眼镜双眼同时显示，右眼水平镜像。", 14, R.color.projector_muted);
        hint.setPadding(0, dp(2), 0, dp(4));
        upper.addView(hint);
        grid = stack();
        upper.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        selection = text("", 14, R.color.projector_text);
        selection.setPadding(0, dp(3), 0, dp(8));
        upper.addView(selection);

        TextView pad = new TextView(activity) {
            @Override public boolean onTouchEvent(MotionEvent event) {
                if (touch(this, event)) performClick();
                return true;
            }
            @Override public boolean performClick() { return super.performClick(); }
        };
        pad.setText("触摸板\n拖动移动选中的点");
        pad.setTextSize(18);
        pad.setTextColor(activity.getColor(R.color.projector_muted));
        pad.setGravity(Gravity.CENTER);
        pad.setBackground(panel());
        content.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));
        row(content, button("导出文件", () -> {
                    if (pointer < 0) export.accept(draft.field());
                }),
                button("保存为配置", () -> {
                    if (pointer < 0) save.accept(draft.field());
                }));
        dialog.setContentView(content);
    }

    void show() {
        dialog.show();
        buildGrid();
        updatePreview();
    }

    void dismiss() { dialog.dismiss(); }

    private void buildGrid() {
        grid.removeAllViews();
        int side = draft.field().side;
        points = new Button[side * side];
        for (int y = 0; y < side; y++) {
            LinearLayout line = new LinearLayout(activity);
            grid.addView(line, new LinearLayout.LayoutParams(-1, 0, 1));
            for (int x = 0; x < side; x++) {
                int index = y * side + x;
                Button button = points[index] = button("", () -> {
                    if (pointer >= 0) return;
                    point = index;
                    updatePreview();
                });
                button.setContentDescription(activity.getString(R.string.control_point_index, y + 1, x + 1));
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -1, 1);
                size.setMargins(dp(2), dp(2), dp(2), dp(2));
                line.addView(button, size);
            }
        }
    }

    private void resize(int side) {
        if (pointer >= 0) return;
        ControlPointCalibration before = draft.field();
        if (before.side == side) return;
        draft.preview(before.resize(side));
        draft.commit(before);
        gridChanged(before.side);
    }

    private void undo() {
        if (pointer >= 0) return;
        int oldSide = draft.field().side;
        if (draft.undo().side != oldSide) gridChanged(oldSide);
        else updatePreview();
    }

    private void gridChanged(int oldSide) {
        int newSide = draft.field().side;
        float scale = (newSide - 1f) / (oldSide - 1);
        point = Math.round((point / oldSide) * scale) * newSide + Math.round((point % oldSide) * scale);
        buildGrid();
        updatePreview();
    }

    private boolean touch(View pad, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0);
                startX = event.getX();
                startY = event.getY();
                dragOrigin = draft.field();
            }
            case MotionEvent.ACTION_MOVE -> move(pad, event);
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.getActionIndex()) == pointer) {
                    move(pad, event);
                    boolean tap = draft.field().equals(dragOrigin) && event.getActionMasked() == MotionEvent.ACTION_UP;
                    draft.commit(dragOrigin);
                    pointer = -1;
                    dragOrigin = null;
                    undo.setEnabled(draft.canUndo());
                    return tap;
                }
            }
            case MotionEvent.ACTION_CANCEL -> {
                if (dragOrigin != null) draft.preview(dragOrigin);
                pointer = -1;
                dragOrigin = null;
                updatePreview();
            }
        }
        return false;
    }

    private void move(View pad, MotionEvent event) {
        int index = event.findPointerIndex(pointer);
        if (index < 0) return;
        // Equal physical drag distances move equally on either axis.
        float scale = 220f / Math.max(1, pad.getWidth());
        int x = dragOrigin.offset(point, 0) + Math.round((event.getX(index) - startX) * scale);
        int y = dragOrigin.offset(point, 1) + Math.round((event.getY(index) - startY) * scale);
        ControlPointCalibration next = dragOrigin.withPoint(point, x, y);
        if (!next.equals(draft.field())) {
            draft.preview(next);
            updatePreview();
        }
    }

    private void updatePreview() {
        ControlPointCalibration field = draft.field();
        for (int i = 0; i < points.length; i++) {
            Button button = points[i];
            int x = field.offset(i, 0), y = field.offset(i, 1);
            String marker = x != 0 || y != 0 ? "◆" : "•";
            if (!marker.contentEquals(button.getText())) button.setText(marker);
            if ((i == point) != button.isSelected()) mark(button, i == point);
        }
        mark(grid3, field.side == 3);
        mark(grid5, field.side == 5);
        undo.setEnabled(draft.canUndo());
        selection.setText(activity.getString(R.string.control_point_readout, point / field.side + 1,
                point % field.side + 1, field.offset(point, 0) / 10.0, field.offset(point, 1) / 10.0));
        preview.accept(new ControlPointCalibration.Preview(field, point));
    }

    private void mark(Button button, boolean active) {
        button.setSelected(active);
        button.setBackgroundTintList(ColorStateList.valueOf(activity.getColor(
                active ? R.color.projector_accent : R.color.projector_control)));
        button.setTextColor(activity.getColor(active ? R.color.projector_ink : R.color.projector_text));
    }

    private GradientDrawable panel() {
        GradientDrawable background = new GradientDrawable();
        background.setColor(activity.getColor(R.color.projector_panel));
        background.setStroke(dp(1), activity.getColor(R.color.projector_outline));
        background.setCornerRadius(dp(16));
        return background;
    }

    private LinearLayout stack() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void row(LinearLayout parent, View... children) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (View child : children) row.addView(child, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private Button button(String label, Runnable pressed) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setText(label);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setMinimumHeight(0);
        button.setMinHeight(dp(44));
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setOnClickListener(view -> pressed.run());
        mark(button, false);
        return button;
    }

    private TextView text(String label, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(activity.getColor(color));
        return view;
    }

    private int dp(int size) { return Math.round(activity.getResources().getDisplayMetrics().density * size); }
}
