package android.view;

import android.content.Context;

public class View {
    public View(Context context) {}

    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;

    public interface OnClickListener {
        void onClick(View v);
    }

    public void setVisibility(int visibility) {}
    public void setEnabled(boolean enabled) {}
}
