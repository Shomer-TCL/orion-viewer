/*
 * Orion Viewer - pdf, djvu, xps and cbz file viewer for android devices
 *
 * Copyright (C) 2011-2013  Michael Bogdanov & Co
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package universe.constellation.orion.viewer.prefs;


import android.preference.Preference;

import universe.constellation.orion.viewer.LastPageInfo;

import java.lang.reflect.Field;

import static universe.constellation.orion.viewer.LoggerKt.log;

/**
 * User: mike
 * Date: 07.09.12
 * Time: 12:16
 */
public class OrionPreferenceUtil {

    public interface OnBookValueWritten {
        void update(Object value);
    }

    public static boolean persistValue(OrionApplication context, String key, String value) {
        return persistBookValue(context.getCurrentBookParameters(), key, value,
                written -> ((OrionApplication) context.getApplicationContext()).processBookOptionChange(key, written));
    }

    public static boolean persistBookValue(LastPageInfo info, String key, String value, OnBookValueWritten onWritten) {
        if (info != null) {
            try {
                Field f = info.getClass().getDeclaredField(key);
                Class<?> clazz = f.getType();
                Object resultValue = value;
                if (int.class.equals(clazz)) {
                    resultValue = Integer.valueOf(value);
                }
                f.set(info, resultValue);
                onWritten.update(resultValue);
                return true;
            } catch (Exception e) {
                log("Error on persisting value", e);
            }
        }
        return false;
    }

    public static int getPersistedInt(String key, int defaultReturnValue, OrionApplication appContext) {
        return getBookInt(key, defaultReturnValue, appContext.getCurrentBookParameters());
    }

    public static int getBookInt(String key, int defaultReturnValue, LastPageInfo info) {
        if (info != null) {
            try {
                Field f = info.getClass().getDeclaredField(key);
                return (Integer) f.get(info);
            } catch (Exception e) {
                log("Error on read value", e);
            }
        }
        return defaultReturnValue;
    }

    public static String getPersistedString(String key, String defaultReturnValue, OrionApplication applicationContext) {
        return getBookString(key, defaultReturnValue, applicationContext.getCurrentBookParameters());
    }

    public static String getBookString(String key, String defaultReturnValue, LastPageInfo info) {
        if (info != null) {
            try {
                Field f = info.getClass().getDeclaredField(key);
                return f.get(info).toString();
            } catch (Exception e) {
                log("Error on read value", e);
            }
        }
        return defaultReturnValue;
    }
}
