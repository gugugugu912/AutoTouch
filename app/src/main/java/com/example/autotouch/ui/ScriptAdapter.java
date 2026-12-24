package com.example.autotouch.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.autotouch.floatwin.Ui;
import com.example.autotouch.model.Script;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 脚本列表适配器：复用 convert + 摘要预计算 */
public class ScriptAdapter extends BaseAdapter {

    private final Context c;
    private final List<Script> data = new ArrayList<>();
    private final List<String> infoCache = new ArrayList<>();
    private final List<String> timeCache = new ArrayList<>();
    private final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

    private static class Holder {
        TextView name, info, time;
    }

    public ScriptAdapter(Context c, List<Script> list) {
        this.c = c;
        set(list);
    }

    public void set(List<Script> list) {
        data.clear();
        infoCache.clear();
        timeCache.clear();
        if (list != null) {
            for (Script s : list) {
                if (s == null) continue;
                data.add(s);
                String rep = s.repeat <= 0 ? "∞" : String.valueOf(s.repeat);
                infoCache.add(s.actions.size() + " 步 · 次数 " + rep
                        + " · 间隔 " + s.interval + "ms · 速度 " + s.speed + "%");
                long ms = s.scaledDelay();
                timeCache.add("单轮约 " + ms + "ms · " + fmt.format(new Date(s.createdAt)));
            }
        }
        notifyDataSetChanged();
    }

    public Script item(int pos) {
        return pos >= 0 && pos < data.size() ? data.get(pos) : null;
    }

    @Override public int getCount() { return data.size(); }
    @Override public Object getItem(int pos) { return item(pos); }
    @Override public long getItemId(int pos) { return pos; }

    @Override public View getView(int pos, View convert, ViewGroup parent) {
        Holder h;
        LinearLayout card;
        if (convert instanceof LinearLayout
                && ((LinearLayout) convert).getTag() instanceof Holder) {
            card = (LinearLayout) convert;
            h = (Holder) card.getTag();
        } else {
            card = Ui.col(c);
            card.setBackground(Ui.round(c, 0xFFFFFFFF, 12, Ui.BG_DEEP, 1));
            int p = Ui.dp(c, 10);
            card.setPadding(p, p, p, p);
            h = new Holder();
            h.name = Ui.text(c, "", 15, Ui.TXT, true);
            h.info = Ui.text(c, "", 12, 0xFF5D6D7E, false);
            h.time = Ui.text(c, "", 11, 0xFF7FB3D5, false);
            card.addView(h.name, Ui.lp(-1, -2, 0));
            card.addView(h.info, Ui.lp(-1, -2, 0));
            card.addView(h.time, Ui.lp(-1, -2, 0));
            card.setTag(h);
        }
        h.name.setText(data.get(pos).name);
        h.info.setText(infoCache.get(pos));
        h.time.setText(timeCache.get(pos));
        return card;
    }
}
