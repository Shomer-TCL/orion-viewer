package universe.constellation.orion.viewer.dialog;

import static universe.constellation.orion.viewer.LoggerKt.isTraceEnabled;
import static universe.constellation.orion.viewer.LoggerKt.log;
import static universe.constellation.orion.viewer.UtilKt.toAbsoluteRect;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;


import java.util.ArrayList;
import java.util.List;

import kotlin.Unit;
import universe.constellation.orion.viewer.Controller;
import universe.constellation.orion.viewer.DocPlaceKt;
import universe.constellation.orion.viewer.LastPageInfo;
import universe.constellation.orion.viewer.NavKind;
import universe.constellation.orion.viewer.OrionViewerActivity;
import universe.constellation.orion.viewer.PageWalker;
import universe.constellation.orion.viewer.R;
import universe.constellation.orion.viewer.dpad.OkHold;
import universe.constellation.orion.viewer.layout.LayoutPosition;
import universe.constellation.orion.viewer.layout.LayoutStrategy;
import universe.constellation.orion.viewer.layout.SimpleLayoutStrategy;
import universe.constellation.orion.viewer.prefs.GlobalOptions;
import universe.constellation.orion.viewer.search.SearchTask;
import universe.constellation.orion.viewer.util.ColorUtil;
import universe.constellation.orion.viewer.util.Util;
import universe.constellation.orion.viewer.view.ColorStuff;
import universe.constellation.orion.viewer.view.DrawContext;
import universe.constellation.orion.viewer.view.DrawTask;
import universe.constellation.orion.viewer.view.OrionDrawScene;

public class SearchDialog extends DialogFragment {

    private SearchTask myTask;

    private List<SubBatch> screens;

    private String lastSearch = null;

    private int lastPosition;

    private volatile int lastDirectionOnSearch = 0;

    private OrionDrawScene searchScene;

    private EditText searchField;
    private OkHold centerPress;
    private OkHold softPress;

    private final SearchResultRenderer lastSearchResultRenderer = new SearchResultRenderer();

    private static final int ALPHA = 150;

    public static SearchDialog newInstance() {
        SearchDialog fragment = new SearchDialog();
        Bundle args = new Bundle();
        fragment.setArguments(args);
        fragment.setStyle(STYLE_NO_FRAME, 0);
        return fragment;
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        Dialog dialog = requireDialog();
        dialog.setCanceledOnTouchOutside(true);
        OrionViewerActivity orionViewerActivity = requireOrionActivity();
        final Controller controller = orionViewerActivity.getController();
        if (controller == null) {
            dismissAllowingStateLoss();
            return null;
        }


        Window window = dialog.getWindow();
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams wlp = window.getAttributes();
        wlp.gravity = Gravity.TOP;
        int toolbarHeight = orionViewerActivity.isNewUI() ? 0 : orionViewerActivity.getToolbar().getHeight();
        wlp.y = toolbarHeight + 5;

        window.setAttributes(wlp);
        window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));

        dialog.setContentView(R.layout.search_dialog);
        View resultView = super.onCreateView(inflater, container, savedInstanceState);

        searchField = dialog.findViewById(R.id.searchText);

        int textColor = com.google.android.material.color.MaterialColors.getColor(orionViewerActivity, R.attr.shomerText, 0xff14202e);
        searchField.setTextColor(textColor);

        //the previous query, selected: enter continues it, typing replaces it
        searchField.setText(savedQuery(orionViewerActivity));
        searchField.selectAll();
        searchField.setOnEditorActionListener((v, actionId, event) -> {
            if (event != null) {
                //a hardware keyboard: search on key down, and take the key up too, or the
                //text view performs the editor action on it and searches once more
                boolean isEnterKey = event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER;
                if (isEnterKey && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    doSearch(searchField, controller.getCurrentPage(), +1, controller);
                }
                return isEnterKey;
            }
            //keyboards ignoring imeOptions send go or done instead of search
            boolean isSearchAction = actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE;
            if (isSearchAction) {
                doSearch(searchField, controller.getCurrentPage(), +1, controller);
            }
            return isSearchAction;
        });

        android.widget.TextView searchNext = dialog.findViewById(R.id.searchNext);
        searchNext.setOnClickListener(v -> doSearch(searchField, controller.getCurrentPage(), +1, controller));

        android.widget.TextView searchPrev = dialog.findViewById(R.id.searchPrev);
        searchPrev.setOnClickListener(v -> doSearch(searchField, controller.getCurrentPage(), -1, controller));
        dialog.findViewById(R.id.searchClose).setOnClickListener(v -> dismiss());
        final View decor = window.getDecorView();
        final OkHold soft = new OkHold();
        softPress = soft;
        soft.bindTo(decor);
        dialog.setOnKeyListener((d, code, event) -> {
            if (code != KeyEvent.KEYCODE_SOFT_LEFT && code != KeyEvent.KEYCODE_SOFT_RIGHT) {
                soft.clear(); return false;
            }
            soft.onKey(event, () -> new OkHold.Target(
                    () -> dialog.isShowing() && decor.hasWindowFocus() && requireOrionActivity().getController() == controller,
                    () -> {
                        if (code == KeyEvent.KEYCODE_SOFT_RIGHT) dismiss();
                        else doSearch(searchField, controller.getCurrentPage(), -1, controller);
                        return Unit.INSTANCE;
                    }, null, () -> Unit.INSTANCE));
            return true;
        });


        //Shomer copy: keypad. OK searches (or goes to the next hit), Down/Up go to the next/previous hit;
        //Left/Right and every other key stay with the text field
        final EditText ownedField = searchField;
        final OkHold ownedCenterPress = new OkHold();
        centerPress = ownedCenterPress;
        ownedCenterPress.bindTo(ownedField);
        ownedField.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                ownedCenterPress.onKey(event, () -> {
                    if (!ownsCenterPress(ownedCenterPress, ownedField, controller)) return null;
                    return new OkHold.Target(
                            () -> ownsCenterPress(ownedCenterPress, ownedField, controller),
                            () -> {
                                doSearch(ownedField, controller.getCurrentPage(), +1, controller);
                                return Unit.INSTANCE;
                            },
                            null,
                            () -> Unit.INSTANCE
                    );
                });
                return true;
            }
            ownedCenterPress.clear();
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    doSearch(searchField, controller.getCurrentPage(), keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? +1 : -1, controller);
                }
                return true;
            }
            return false;
        });

        searchScene = orionViewerActivity.getView();
        searchScene.addTask(lastSearchResultRenderer);

        myTask = new SearchTask(orionViewerActivity, controller) {
            @Override
            protected void onResult(Controller.SearchHit result) {
                boolean forward = lastDirectionOnSearch == +1;
                LayoutPosition position = new LayoutPosition();
                LayoutStrategy layoutStrategy = controller.getLayoutStrategy();
                PageWalker walker = layoutStrategy.getWalker();
                layoutStrategy.reset(position, result.getInfo(), forward);

                List<SubBatch> subBatches = prepareResults(result, forward, position, walker, layoutStrategy);
                lastPosition = forward ? 0 : subBatches.size() - 1;
                screens = subBatches;

                SubBatch toShow = subBatches.get(lastPosition);
                toShow.active += lastDirectionOnSearch;
                drawBatch(toShow, controller);
            }

            @NonNull
            private List<SubBatch> prepareResults(Controller.SearchHit result, boolean forward, LayoutPosition position, PageWalker walker, LayoutStrategy layoutStrategy) {
                List<SubBatch> screens = new ArrayList<>();
                RectF[] searchBoxes = result.getSearchBoxes();
                final boolean trace = isTraceEnabled();

                for (RectF searchBox : searchBoxes) {
                    if (trace) log("Scaling rect " + searchBox);
                    Util.scale(searchBox, position.getDocZoom());
                }

                RectF temp = new RectF();
                do {
                    SubBatch sb = null;
                    RectF screenArea = toAbsoluteRect(position);
                    if (trace) log("Area " + screenArea);
                    for (RectF searchBox : searchBoxes) {
                        float square1 = searchBox.width() * searchBox.height();
                        if (temp.setIntersect(searchBox, screenArea)) {
                            if (trace) log("Rect " + searchBox);
                            float square2 = temp.width() * temp.height();
                            if (square2 >= square1 / 9) { /*33%*/
                                if (sb == null) {
                                    sb = new SubBatch();
                                    sb.lp = position.deepCopy();
                                }
                                sb.rects.add(searchBox);
                            }
                        }
                    }
                    if (sb != null) {
                        sb.active = forward ? -1 : sb.rects.size();
                        screens.add(sb);
                    }
                } while (forward ? !walker.next(position, layoutStrategy.getLayout()) : !walker.prev(position, layoutStrategy.getLayout()));

                if (screens.isEmpty()) {
                    log("Adding fake batch");
                    SubBatch sb = new SubBatch();
                    sb.lp = position.deepCopy();
                    screens.add(sb);
                }
                return screens;
            }
        };
        return resultView;
    }

    @Override
    public void onActivityCreated(Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        if (searchField == null) return;
        getDialog().getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        searchField.requestFocus();
    }


    @Override
    public void onDestroyView() {
        closeSearch();
        searchField = null;
        super.onDestroyView();
    }

    public void onControllerClosing() {
        closeSearch();
        if (isAdded()) dismissAllowingStateLoss();
    }

    private boolean ownsCenterPress(OkHold press, EditText field, Controller controller) {
        if (centerPress != press || searchField != field || !isAdded()
                || !field.hasFocus() || !field.hasWindowFocus()) return false;
        OrionViewerActivity activity = requireOrionActivity();
        return activity.getController() == controller && controller.getRootJob().isActive()
                && !activity.isFinishing() && !activity.hasOrionActivityDestroyed();
    }

    @Override
    public void onPause() {
        if (centerPress != null) centerPress.clear();
        super.onPause();
    }

    @Override
    public void onStart() {
        super.onStart();
        Window w = requireDialog().getWindow();
        if (w != null) {
            int edge = Math.round(8 * getResources().getDisplayMetrics().density);
            w.setLayout(Math.max(1, getResources().getDisplayMetrics().widthPixels - edge), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        }
    }

    private void closeSearch() {
        if (softPress != null) { softPress.clear(); softPress = null; }
        if (centerPress != null) {
            centerPress.clear();
            centerPress = null;
        }
        if (myTask != null) {
            myTask.stop();
            myTask = null;
        }
        lastSearchResultRenderer.setBatch(null);
        if (searchScene != null) {
            searchScene.removeTask(lastSearchResultRenderer);
            searchScene = null;
        }
        screens = null;
        lastSearch = null;
    }

    private void doSearch(EditText searchField, int page, int direction, Controller controller) {
        if (myTask == null || searchField == null || requireOrionActivity().getController() != controller
                || !controller.getRootJob().isActive()) return;
        InputMethodManager inputManager = (InputMethodManager) requireActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
        inputManager.hideSoftInputFromWindow(searchField.getWindowToken(), InputMethodManager.HIDE_NOT_ALWAYS);

        boolean performRealSearch = false;
        String newSearch = searchField.getText().toString();
        if (newSearch.isEmpty()) {
            myTask.stop();
            lastSearchResultRenderer.setBatch(null);
            screens = null;
            lastSearch = null;
            requireOrionActivity().showAlert(R.string.msg_error, R.string.msg_specify_keyword_for_search);
            return;
        }
        lastDirectionOnSearch = direction;
        saveQuery(requireOrionActivity(), newSearch);

        if (newSearch.equals(lastSearch) && screens != null) {
            //iterate
            if (!Util.inRange(screens, lastPosition)) {
                performRealSearch = true;
            }
            if (!performRealSearch) {
                SubBatch subBatch = screens.get(lastPosition);
                subBatch.active += lastDirectionOnSearch;

                if (!Util.inRange(subBatch.rects, subBatch.active)) {
                    lastPosition += lastDirectionOnSearch;
                    if (!Util.inRange(screens, lastPosition)) {
                        performRealSearch = true;
                        page += lastDirectionOnSearch;
                    } else {
                        subBatch = screens.get(lastPosition);
                        subBatch.active += lastDirectionOnSearch;
                    }
                }
            }
        } else {
            performRealSearch = true;
            lastSearch = null;
            screens = null;
        }

        if (performRealSearch) {
            log("Real search for " + page);
            lastSearchResultRenderer.setBatch(null);
            screens = null;
            myTask.go(newSearch, direction, page, (SimpleLayoutStrategy) controller.getLayoutStrategy());
        } else {
            SubBatch subBatch = screens.get(lastPosition);
            drawBatch(subBatch, controller);
        }

        lastSearch = newSearch;
    }

    /** The query this book was last searched for, else the one searched for last in any book. */
    @NonNull
    private static String savedQuery(OrionViewerActivity activity) {
        LastPageInfo info = activity.getLastPageInfo();
        String bookQuery = info != null ? info.lastSearchQuery : "";
        return bookQuery.isEmpty() ? activity.getGlobalOptions().getLAST_SEARCH_QUERY().getValue() : bookQuery;
    }

    private static void saveQuery(OrionViewerActivity activity, String query) {
        LastPageInfo info = activity.getLastPageInfo();
        if (info != null) {
            info.lastSearchQuery = query;
        }
        GlobalOptions options = activity.getGlobalOptions();
        if (!query.equals(options.getLAST_SEARCH_QUERY().getValue())) {
            options.saveStringProperty(options.getLAST_SEARCH_QUERY().getKey(), query);
        }
    }

    @NonNull
    private OrionViewerActivity requireOrionActivity() {
        return (OrionViewerActivity) requireActivity();
    }

    private void drawBatch(SubBatch subBatch, Controller controller) {
        log("lastDirectionOnSearch = " + lastDirectionOnSearch);
        log("lastPosition = " + lastPosition);
        log("lastIndex = " + subBatch.active);
        log("page = " + subBatch.lp.getPageNumber());
        log("Rect " + toAbsoluteRect(subBatch.lp));

        lastSearchResultRenderer.setBatch(subBatch);
        //hits are steps of one series: "back" returns to where the search started
        controller.goTo(DocPlaceKt.toDocPlace(subBatch.lp), NavKind.STEP);
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        closeSearch();
        super.onDismiss(dialog);
    }

    private static class SubBatch {
        List<RectF> rects = new ArrayList<>();

        int active = -1;

        LayoutPosition lp;
    }

    static class SearchResultRenderer implements DrawTask {

        private SubBatch batch;

        private static final int activeAlpha = 128;
        private static final int generalAlpha = 64;

        public SearchResultRenderer() {

        }

        @Override
        public boolean accept(int page) {
            return batch != null && batch.lp.getPageNumber() == page;
        }

        public void setBatch(SubBatch batch) {
            this.batch = batch;
        }

        @Override
        public void drawOnCanvas(@NonNull Canvas canvas, @NonNull ColorStuff stuff, DrawContext drawContext) {
            if (batch != null) {
                if (isTraceEnabled()) log("Draw search results");
                Paint paint = stuff.getBorderPaint();
                List<RectF> rects = batch.rects;
                int index = 0;
                int prevAlpha = paint.getAlpha();
                Paint.Style style = paint.getStyle();
                paint.setStyle(Paint.Style.FILL);
                for (RectF rect : rects) {
                    paint.setAlpha(index++ == batch.active ? activeAlpha : generalAlpha);
                    int left = batch.lp.getX().getMarginLeft();
                    int top = batch.lp.getY().getMarginLeft();
                    canvas.drawRect(rect.left - left, rect.top - top, rect.right - left, rect.bottom - top, paint);
                }
                paint.setAlpha(prevAlpha);
                paint.setStyle(style);
            }
        }
    }

}
