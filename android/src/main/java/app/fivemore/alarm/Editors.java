package app.fivemore.alarm;

import android.app.Dialog;
import android.os.Bundle;
import android.os.Parcelable;
import android.util.SparseArray;
import android.widget.LinearLayout;

/**
 * A single focused editor per activity. Detached fields participate in normal view-state saving.
 */
final class Editors {
  private final SparseArray<LinearLayout> forms = new SparseArray<>();
  private final Theme theme;
  private final Runnable refresh;
  private int current;
  private Dialog dialog;

  Editors(Theme theme, Runnable refresh) {
    this.theme = theme;
    this.refresh = refresh;
  }

  LinearLayout form(int title) {
    LinearLayout body = theme.column();
    body.setPadding(0, theme.dp(3), 0, theme.dp(6));
    forms.put(title, body);
    return body;
  }

  void open(int title) {
    if (dialog != null) return;
    current = title;
    dialog =
        theme.sheet(
            title,
            forms.get(title),
            () -> {
              current = 0;
              dialog = null;
              refresh.run();
            });
  }

  void save(Bundle out) {
    SparseArray<Parcelable> values = new SparseArray<>();
    for (int i = 0; i < forms.size(); i++) forms.valueAt(i).saveHierarchyState(values);
    out.putSparseParcelableArray("draft", values);
    if (dialog != null) {
      out.putInt("editor", current);
      out.putBundle("editorState", dialog.onSaveInstanceState());
    }
  }

  void restore(Bundle state) {
    if (state == null) return;
    SparseArray<Parcelable> values = state.getSparseParcelableArray("draft");
    if (values != null) {
      for (int i = 0; i < forms.size(); i++) forms.valueAt(i).restoreHierarchyState(values);
    }
    int title = state.getInt("editor");
    if (forms.get(title) != null) {
      open(title);
      dialog.onRestoreInstanceState(state.getBundle("editorState"));
    }
  }

  void close() {
    if (dialog != null) {
      dialog.setOnDismissListener(null);
      dialog.dismiss();
      dialog = null;
    }
  }
}
