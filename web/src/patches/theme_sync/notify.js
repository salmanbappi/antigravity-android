/**
 * patches/theme_sync/notify.js - push the resolved theme to native Android.
 */
function notify() {
  var theme = resolveTheme();
  if (theme === state.last) return theme;
  state.last = theme;
  state.notifications++;
  try {
    var isDark = (theme === 'dark');
    document.documentElement.classList.toggle('dark', isDark);
    document.documentElement.classList.toggle('light', !isDark);
    document.documentElement.style.colorScheme = theme;
  } catch (e) { /* ignore */ }
  try {
    if (typeof window.__agCallNative__ === 'function') {
      state.hasAndroid = true;
      if (window.Android && typeof window.Android.setThemeByUser === 'function') {
        window.__agCallNative__('setThemeByUser', theme);
      } else if (window.Android && typeof window.Android.setTheme === 'function') {
        window.__agCallNative__('setTheme', theme);
      }
      if (window.Android && typeof window.Android.onVisualThemeChanged === 'function') {
        window.__agCallNative__('onVisualThemeChanged', theme);
      }
    }
  } catch (e) { /* never throw into JS */ }
  return theme;
}
