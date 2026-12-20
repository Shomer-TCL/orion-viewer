package universe.constellation.orion.viewer.prefs;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import universe.constellation.orion.viewer.*;
import universe.constellation.orion.viewer.dpad.FlipKeysKt;

import java.util.*;

import static universe.constellation.orion.viewer.LoggerKt.log;

import androidx.annotation.NonNull;

public class OrionKeyBinderActivity extends OrionBaseActivity {

    private TextView statusText;

    private ListView bindedKeys;

    private int defaultColor;

    private KeyListAdapter adapter;
    private static final int EDIT_BINDING = 1;
    private static final int EDIT_TYPE_KEY = 2;
    private static final String PENDING_BINDING = "orion.key_binder_pending";
    private BindingRequest pendingBinding;
    private KeyPress keyPress;

    @SuppressLint("MissingSuperCall")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        onOrionCreate(savedInstanceState, R.layout.key_binder, true, true);
        if (savedInstanceState != null) {
            pendingBinding = BindingRequest.restore(savedInstanceState.getBundle(PENDING_BINDING));
        }

        Button button = findViewById(R.id.reset_bind);
        button.setOnClickListener(view -> {
            if (pendingBinding != null) pendingBinding.invalidated = true;
            //Shomer copy: reset goes back to the keypad key map, not to no keys at all
            FlipKeysKt.resetFlipKeys(getOrionApplication().getKeyBindingPrefs());
            adapter = new KeyListAdapter(this, getOrionApplication().getKeyBindingPrefs().getAllProperties());
            bindedKeys.setAdapter(adapter);
        });

        statusText = findViewById(R.id.key_binder_message);
        defaultColor = statusText.getTextColors().getDefaultColor();
        bindedKeys = findViewById(R.id.binded_keys);
        Map<String, ?> props = getOrionApplication().getKeyBindingPrefs().getAllProperties();
        adapter = new KeyListAdapter(this, props);
        bindedKeys.setAdapter(adapter);
        bindedKeys.setOnItemClickListener(new AdapterView.OnItemClickListener() {

            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                KeyCodeAndAction keyCodeAndAction = (KeyCodeAndAction) parent.getAdapter().getItem(position);
                selectAction(keyCodeAndAction.keyCode, keyCodeAndAction.isLong);
            }
        });

        bindedKeys.setFocusable(false);
        button.setFocusable(false);
    }

    //every key, the left soft key too, is captured here to be bound
    @Override
    protected boolean hasAppMenu() {
        return false;
    }

    @Override
    protected boolean showsSoftKeyBar() {
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateButtons();
    }

    public void updateButtons() {
//        binding = false;
//        button = null;
//
//        Button button = (Button) findViewById(R.id.next_bind);
//        GlobalOptions options = getOrionContext().getOptions();
//        button.setText(options.getNextKey()== - 1 ? "Not binded" : "Binded to " + options.getNextKey());
//
//        button = (Button) findViewById(R.id.prev_bind);
//        button.setText(options.getPrevKey()== -1 ? "Not binded" : "Binded to " + options.getPrevKey());
//
//        statusText.setText("");
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pendingBinding != null) state.putBundle(PENDING_BINDING, pendingBinding.save());
    }

    @Override
    protected void onPause() {
        keyPress = null;
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        if (!hasFocus) keyPress = null;
        super.onWindowFocusChanged(hasFocus);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EDIT_BINDING) return;
        BindingRequest request = pendingBinding;
        pendingBinding = null;
        if (request == null || request.invalidated || resultCode != Activity.RESULT_OK || data == null || data.getExtras() == null) return;

        Bundle extras = data.getExtras();
        if (!request.token.equals(extras.get(ActionListActivity.EXTRA_EDIT_TOKEN)) ||
                !Integer.valueOf(EDIT_TYPE_KEY).equals(extras.get(ActionListActivity.EXTRA_EDIT_TYPE)) ||
                !Integer.valueOf(request.key).equals(extras.get("keyCode")) ||
                !Boolean.valueOf(request.isLong).equals(extras.get("isLong"))) return;
        Object selected = extras.get("code");
        if (!(selected instanceof Integer)) return;
        int code = (Integer) selected;
        Action action = Action.getAction(code);
        if (action.code != code) return;

        String prefKey = UtilKt.getPrefKey(request.key, request.isLong);
        if (getOrionApplication().getKeyBindingPrefs().getInt(prefKey, -1) != request.originalCode) return;
        if (action == Action.NONE) {
            getOrionApplication().getKeyBindingPrefs().removePreference(prefKey);
            adapter.remove(new KeyCodeAndAction(request.key, action, request.isLong));
        } else {
            getOrionApplication().getKeyBindingPrefs().putIntPreference(prefKey, code);
            adapter.insertOrUpdate(new KeyCodeAndAction(request.key, action, request.isLong));
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!doKeyTrack(keyCode)) {
            keyPress = null;
            return super.onKeyDown(keyCode, event);
        }
        if (event.isCanceled() || pendingBinding != null) {
            keyPress = null;
        } else if (event.getRepeatCount() == 0) {
            keyPress = new KeyPress(event);
            event.startTracking();
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        KeyPress press = keyPress;
        keyPress = null;
        if (!doKeyTrack(keyCode)) return super.onKeyUp(keyCode, event);
        if (press != null && press.matches(event) && pendingBinding == null) processKey(keyCode, false);
        return true;
    }

    @Override
    public boolean onKeyLongPress(int keyCode, KeyEvent event) {
        if (!doKeyTrack(keyCode)) return super.onKeyLongPress(keyCode, event);
        KeyPress press = keyPress;
        if (press == null || !press.matches(event) || pendingBinding != null) return false;
        keyPress = null;
        return processKey(keyCode, true);
    }

    private boolean processKey(int keyCode, boolean isLong) {
        log("KeyBinder: on key down " + keyCode + (isLong ? " long press" : ""));
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            statusText.setText(R.string.key_binder_warning);
            statusText.setTextColor(Color.RED);
            return false;
        }
        statusText.setText(R.string.key_binder_message);
        statusText.setTextColor(defaultColor);
        selectAction(keyCode, isLong);
        return true;
    }

    private void selectAction(int keyCode, boolean isLong) {
        if (pendingBinding != null) return;
        int original = getOrionApplication().getKeyBindingPrefs().getInt(UtilKt.getPrefKey(keyCode, isLong), -1);
        BindingRequest request = new BindingRequest(UUID.randomUUID().toString(), keyCode, isLong, original);
        Intent intent = new Intent(this, ActionListActivity.class);
        intent.putExtra("code", original == -1 ? 0 : original);
        intent.putExtra(ActionListActivity.EXTRA_EDIT_TYPE, EDIT_TYPE_KEY);
        intent.putExtra(ActionListActivity.EXTRA_EDIT_TOKEN, request.token);
        intent.putExtra("keyCode", keyCode);
        intent.putExtra("isLong", isLong);
        pendingBinding = request;
        try {
            startActivityForResult(intent, EDIT_BINDING);
        } catch (RuntimeException e) {
            if (pendingBinding == request) pendingBinding = null;
            throw e;
        }
    }

    private static final class KeyPress {
        final int key;
        final int device;
        final long downTime;

        KeyPress(KeyEvent event) {
            key = event.getKeyCode();
            device = event.getDeviceId();
            downTime = event.getDownTime();
        }

        boolean matches(KeyEvent event) {
            return !event.isCanceled() && event.getKeyCode() == key && event.getDeviceId() == device &&
                    event.getDownTime() == downTime;
        }
    }

    private static final class BindingRequest {
        final String token;
        final int key;
        final boolean isLong;
        final int originalCode;
        boolean invalidated;

        BindingRequest(String token, int key, boolean isLong, int originalCode) {
            this.token = token;
            this.key = key;
            this.isLong = isLong;
            this.originalCode = originalCode;
        }

        Bundle save() {
            Bundle state = new Bundle();
            state.putString("token", token);
            state.putInt("key", key);
            state.putBoolean("long", isLong);
            state.putInt("original", originalCode);
            state.putBoolean("invalidated", invalidated);
            return state;
        }

        static BindingRequest restore(Bundle state) {
            if (state == null) return null;
            String token = state.getString("token");
            if (token == null) return null;
            int key = state.getInt("key", KeyEvent.KEYCODE_UNKNOWN);
            if (key == KeyEvent.KEYCODE_UNKNOWN) return null;
            BindingRequest request = new BindingRequest(token, key, state.getBoolean("long"), state.getInt("original", -1));
            request.invalidated = state.getBoolean("invalidated");
            return request;
        }
    }

    static class KeyCodeAndAction implements Comparable<KeyCodeAndAction>{
        private final int keyCode;
        private final Action action;
        private final boolean isLong;

        KeyCodeAndAction(int keyCode, Action action, boolean isLong) {
            this.keyCode = keyCode;
            this.action = action;
            this.isLong = isLong;
        }

        @NonNull
        public String toString() {
            return KeyEventNamer.getKeyName(keyCode) + (isLong ? " [long press]" : "");
        }

        public int compareTo(KeyCodeAndAction object2) {
            return keyCode > object2.keyCode ? 1 : (keyCode < object2.keyCode ? -1 : isLong == object2.isLong ? 0 : isLong ? 1 : -1);
        }
    }

    private static class KeyListAdapter extends BaseAdapter {

        private final LayoutInflater mInflater;

        public ArrayList<KeyCodeAndAction> values = new ArrayList<>();

        KeyListAdapter(Context context, Map<String, ?> prefs) {
            mInflater = (LayoutInflater)context.getSystemService(Context.LAYOUT_INFLATER_SERVICE);
            if (prefs != null) {
                for (Map.Entry<String, ?> next : prefs.entrySet()) {
                    String key = next.getKey();
                    Object actionCode = next.getValue();
                    if (!(actionCode instanceof Integer)) continue;
                    Action action = Action.getAction((Integer) actionCode);
                    if (action != Action.NONE) {
                        try {
                            boolean isLong = key.endsWith("long");
                            if (isLong) {
                                key = key.substring(0, key.length() - "long".length());
                            }
                            values.add(new KeyCodeAndAction(Integer.parseInt(key), action, isLong));
                        } catch (Exception e) {
                            log(e);
                        }
                    }
                }
                Collections.sort(values);
            }
        }

        public int getCount() {
            return values.size();
        }

        public KeyCodeAndAction getItem(int position) {
            return values.get(position);
        }

        public long getItemId(int position) {
            return position;
        }


        @SuppressLint("SetTextI18n")
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = mInflater.inflate(android.R.layout.two_line_list_item, parent, false);
            }
            KeyCodeAndAction item = getItem(position);
            TextView action = convertView.findViewById(android.R.id.text2);
            action.setText(item.action.getNameRes());

            TextView code = convertView.findViewById(android.R.id.text1);
            code.setText(KeyEventNamer.getKeyName(item.keyCode) + (item.isLong ? " [long press]" : ""));
            return convertView;
        }

        void insertOrUpdate(KeyCodeAndAction action) {
            int index = Collections.binarySearch(values, action);
            if (index >= 0) {
                values.set(index, action);
            } else {
                index = -index - 1;
                values.add(index, action);
            }
            notifyDataSetChanged();
        }

        public void remove(KeyCodeAndAction action) {
            int index = Collections.binarySearch(values, action);
            if (index >= 0) {
                values.remove(index);
            }
            notifyDataSetChanged();
        }

        public void clear() {
            values.clear();
            notifyDataSetChanged();
        }
    }
}
