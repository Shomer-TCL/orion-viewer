package universe.constellation.orion.viewer.search;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.os.Handler;
import android.os.Looper;

import kotlinx.coroutines.Job;
import universe.constellation.orion.viewer.Controller;
import universe.constellation.orion.viewer.OrionViewerActivity;
import universe.constellation.orion.viewer.R;
import universe.constellation.orion.viewer.layout.SimpleLayoutStrategy;

public abstract class SearchTask {
    private static final int SEARCH_PROGRESS_DELAY = 200;
    private final OrionViewerActivity activity;
    private final Controller controller;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Request current;
    private AlertDialog feedback;

    private final class Request implements Controller.SearchObserver {
        final ProgressDialog progress = new ProgressDialog(activity);
        final Runnable showProgress = () -> {
            if (owns(this)) progress.show();
        };
        Job job;

        @Override
        public void progress(int page) {
            if (owns(this)) progress.setProgress(page);
        }

        @Override
        public void complete(Controller.SearchHit result, boolean failed) {
            if (!owns(this)) return;
            current = null;
            handler.removeCallbacks(showProgress);
            progress.dismiss();
            if (result != null) {
                onResult(result);
            } else {
                feedback = new AlertDialog.Builder(activity)
                        .setTitle(failed ? R.string.msg_error : R.string.warn_text_not_found)
                        .setPositiveButton(R.string.msg_dialog_dismis, null)
                        .show();
            }
        }
    }

    protected SearchTask(OrionViewerActivity activity, Controller controller) {
        this.activity = activity;
        this.controller = controller;
    }

    private boolean owns(Request request) {
        return current == request && activity.getController() == controller
                && controller.getRootJob().isActive() && !activity.isFinishing() && !activity.hasOrionActivityDestroyed();
    }

    protected abstract void onResult(Controller.SearchHit result);

    public void stop() {
        Request request = current;
        current = null;
        if (request != null) {
            handler.removeCallbacks(request.showProgress);
            if (request.job != null) request.job.cancel(null);
            request.progress.dismiss();
        }
        if (feedback != null) {
            feedback.dismiss();
            feedback = null;
        }
    }

    public void go(String text, int direction, int displayPage, SimpleLayoutStrategy layout) {
        stop();
        if (activity.getController() != controller || !controller.getRootJob().isActive()
                || activity.isFinishing() || activity.hasOrionActivityDestroyed()) return;
        Request request = new Request();
        current = request;
        request.progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        request.progress.setTitle(activity.getString(R.string.msg_searching));
        request.progress.setOnCancelListener(dialog -> {
            if (current == request) stop();
        });
        request.progress.setMax(controller.getPageCount());
        request.progress.setProgress(displayPage);
        request.job = controller.launchDocumentSearch(text, displayPage, direction, layout, request);
        handler.postDelayed(request.showProgress, SEARCH_PROGRESS_DELAY);
    }
}
