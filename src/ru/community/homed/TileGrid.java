package ru.community.homed;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * Простая адаптивная сетка плиток с поддержкой "span" (ширина/высота в клетках)
 * и автоматической раскладкой в свободные клетки. Используется в редактируемой
 * сетке вкладки инстанса (перетаскивание и изменение размера плиток).
 */
public class TileGrid extends ViewGroup {
    public static class Item {
        public Tile.Card card;
        public View view;
        public int spanX = 1, spanY = 1;
        public int row, col;
    }

    private final List<Item> items = new ArrayList<>();
    private int cols = 3;
    private int cellH;
    private int gap;
    private int rows;
    private int cellW;

    public TileGrid(Context ctx) {
        super(ctx);
        gap = Ui.dp(ctx, 8);
        cellH = Ui.dp(ctx, 96);
    }

    public void setCols(int cols) {
        this.cols = Math.max(1, cols);
    }

    public void setItems(List<Item> list) {
        items.clear();
        items.addAll(list);
        removeAllViews();
        for (Item it : items) {
            addView(it.view);
        }
        layoutItems();
        requestLayout();
    }

    public List<Item> items() { return items; }

    /** Раскладка: каждая плитка встаёт в первую свободную область cols×rows. */
    private void layoutItems() {
        List<boolean[]> grid = new ArrayList<>();
        rows = 0;
        for (Item it : items) {
            int w = Math.max(1, Math.min(it.spanX, cols));
            int h = Math.max(1, it.spanY);
            int fr = 0, fc = 0;
            boolean found = false;
            for (int r = 0; !found; r++) {
                for (int c = 0; c <= cols - w; c++) {
                    if (!free(grid, r, c, w, h)) continue;
                    fr = r; fc = c; found = true; break;
                }
                if (r > 5000) break;
            }
            while (grid.size() < fr + h) grid.add(new boolean[cols]);
            for (int r = fr; r < fr + h; r++) {
                boolean[] row = grid.get(r);
                for (int c = fc; c < fc + w; c++) row[c] = true;
            }
            it.row = fr;
            it.col = fc;
            rows = Math.max(rows, fr + h);
        }
    }

    private boolean free(List<boolean[]> grid, int r, int c, int w, int h) {
        for (int i = r; i < r + h; i++) {
            if (i >= grid.size()) continue;
            boolean[] row = grid.get(i);
            for (int j = c; j < c + w; j++) {
                if (j >= row.length || row[j]) return false;
            }
        }
        return true;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        cellW = (width - gap * (cols + 1)) / cols;
        if (cellW < 1) cellW = 1;
        int height = gap + rows * (cellH + gap);
        setMeasuredDimension(width, height);
        for (Item it : items) {
            int w = Math.min(it.spanX, cols);
            int cw = cellW * w + gap * (w - 1);
            int ch = cellH * it.spanY + gap * (it.spanY - 1);
            it.view.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY));
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (Item it : items) {
            int w = Math.min(it.spanX, cols);
            int x = gap + it.col * (cellW + gap);
            int y = gap + it.row * (cellH + gap);
            int cw = cellW * w + gap * (w - 1);
            int ch = cellH * it.spanY + gap * (it.spanY - 1);
            it.view.layout(x, y, x + cw, y + ch);
        }
    }

    /** Индекс плитки под точкой (x,y) в координатах TileGrid; -1 если мимо. */
    public int indexAt(float x, float y) {
        int fallback = -1;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            int w = Math.min(it.spanX, cols);
            int ix = gap + it.col * (cellW + gap);
            int iy = gap + it.row * (cellH + gap);
            int cw = cellW * w + gap * (w - 1);
            int ch = cellH * it.spanY + gap * (it.spanY - 1);
            if (x >= ix && x <= ix + cw && y >= iy && y <= iy + ch) return i;
            if (fallback < 0 && y >= iy) fallback = i;
        }
        return fallback;
    }
}
