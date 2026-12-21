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

/** 脚本列表适配器：纯代码构建 item，无需 layout xml */
public class ScriptAdapter extends BaseAdapter {

    private final Context c;
    private final List<Script> data = new ArrayList<>();
    private final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

    public ScriptAdapter(Context c, List<Script> list) {
        this.c = c;
        if (list != null) data.addAll(list);
    }

    public void set(List<Script> list) {
        data.clear();
        if (list != null) data.addAll(list);
        notifyDataSetChanged();
    }

    public Script item(int pos) {
        return pos >= 0 && pos < data.size() ? data.get(pos) : null;
    }

    @Override public int getCount() { return data.size(); }
    @Override public Object getItem(int pos) { return item(pos); }
    @Override public long getItemId(int pos) { return pos; }

    @Override public View getView(int pos, View convert, ViewGroup parent) {
        Script s = data.get(pos);
        LinearLayout card = Ui.col(c);
        card.setBackground(Ui.round(c, 0xFFFFFFFF, 12, Ui.BG_DEEP, 1));
        int p = Ui.dp(c, 10);
        card.setPadding(p, p, p, p);

        card.addView(Ui.text(c, s.name, 15, Ui.TXT, true), Ui.lp(-1, -2, 0));

        String rep = s.repeat <= 0 ? "∞" : String.valueOf(s.repeat);
        String info = s.actions.size() + " 步 · 次数 " + rep
                + " · 间隔 " + s.interval + "ms · 速度 " + s.speed + "%";
        card.addView(Ui.text(c, info, 12, 0xFF5D6D7E, false), Ui.lp(-1, -2, 0));

        long ms = (long) (s.totalDelay() * 100f / Math.max(1, s.speed));
        card.addView(Ui.text(c, "单轮约 " + ms + "ms · " + fmt.format(new Date(s.createdAt)),
                11, 0xFF7FB3D5, false), Ui.lp(-1, -2, 0));
        return card;
    }
}
