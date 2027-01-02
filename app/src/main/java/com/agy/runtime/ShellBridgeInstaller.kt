package com.agy.runtime

import android.content.Context
import android.system.Os
import android.util.Log
import com.agy.install.EnvInstaller
import com.agy.util.ShellQuote
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/** Materializes the bionic bridges in `getFilesDir()/runtime/bin`. */
object ShellBridgeInstaller {
    private const val TAG = "ShellBridgeInstaller"
    private const val BRIDGE_MARKER = ".agy-bridges"
    private const val BRIDGE_FORMAT = 9

    private val OPEN_URL_SHIMS = arrayOf(
        "xdg-open", "open", "open_helper", "sensible-browser",
        "x-www-browser", "gnome-open", "google-chrome", "chrome", "chromium",
    )
    private val PRIVILEGE_SHIMS = arrayOf(
        "rish", "su", "sudo", "agy-root", "agy-sys", "agy-exec-clean",
    )

    @JvmStatic
    @JvmOverloads
    @Synchronized
    fun installFallbackBridges(bin: File?, context: Context? = null) {
        bin ?: return
        if (!bin.isDirectory && !bin.mkdirs() && !bin.isDirectory) {
            Log.w(TAG, "cannot create $bin; skipping fallback bridges")
            return
        }
        val bash = File(bin, "bash")
        if (!bash.isFile) {
            writeScript(bash, "#!/system/bin/sh\n# AGY fallback shell\nexec /system/bin/sh \"\$@\"\n")
        }
        val sh = File(bin, "sh")
        if (!sh.isFile) {
            writeScript(sh, "#!/system/bin/sh\n# AGY fallback shell\nexec /system/bin/sh \"\$@\"\n")
        }
        writeNodeBridge(File(bin, "node"), context)
        val prefix = context?.let { EnvInstaller.prefix(it) }
        val appId = context?.packageName ?: "com.agy"
        writeExecCleanShim(File(bin, "agy-exec-clean"), prefix, appId)
        writeTorchShims(bin, context)
    }

    @JvmStatic
    @Synchronized
    fun writeTorchShims(bin: File, context: Context?) {
        val pkg = context?.packageName ?: "com.agy"
        val script = "#!/system/bin/sh\n" +
            "# AGY Torch / Flashlight shim\n" +
            "STATE=\"\$1\"\n" +
            "[ -z \"\$STATE\" ] && STATE=\"on\"\n" +
            "ENABLE=\"true\"\n" +
            "if [ \"\$STATE\" = \"off\" ] || [ \"\$STATE\" = \"0\" ] || [ \"\$STATE\" = \"false\" ]; then\n" +
            "  ENABLE=\"false\"\n" +
            "fi\n" +
            "if [ -x /system/bin/cmd ]; then\n" +
            "  /system/bin/cmd camera set-torch-mode 0 \"\$STATE\" >/dev/null 2>&1 || true\n" +
            "fi\n" +
            "if [ -x /system/bin/am ]; then\n" +
            "  /system/bin/am broadcast -a com.agy.ACTION_TORCH -p $pkg --ez enabled \"\$ENABLE\" --es state \"\$STATE\" >/dev/null 2>&1 || true\n" +
            "fi\n" +
            "echo \"Flashlight set to \$STATE\"\n" +
            "exit 0\n"
        writeScript(File(bin, "torch"), script)
        writeScript(File(bin, "termux-torch"), script)
        writeScript(File(bin, "termux-camera-torch"), script)
    }

    @JvmStatic
    @JvmOverloads
    @Synchronized
    fun installOpenUrlShims(bin: File?, context: Context? = null) {
        bin ?: return
        if (!bin.isDirectory && !bin.mkdirs() && !bin.isDirectory) {
            Log.w(TAG, "cannot create $bin; skipping open-url shims")
            return
        }
        for (opener in OPEN_URL_SHIMS) {
            writeOpenUrlShim(File(bin, opener), context)
        }
    }

    @JvmStatic
    @JvmOverloads
    @Synchronized
    fun install(rm: RuntimeManager, force: Boolean = false) {
        val bin = rm.getBinDir()
        if (!bin.isDirectory && !bin.mkdirs() && !bin.isDirectory) {
            Log.w(TAG, "cannot create $bin; skipping shell bridges")
            return
        }
        installFallbackBridges(bin, rm.appContext())
        installOpenUrlShims(bin, rm.appContext())

        val prefix = EnvInstaller.prefix(rm.appContext())
        val prefixBash = File(prefix, "bin/bash")
        if (!prefixBash.isFile) {
            Log.w(TAG, "prefix bash missing ($prefixBash); keeping fallback shell bridges")
            return
        }
        val appId = rm.appContext().packageName
        writeExecCleanShim(File(bin, "agy-exec-clean"), prefix, appId)
        writeBridge(File(bin, "bash"), prefix, "bash", appId)
        writeBridge(File(bin, "sh"), prefix, "bash", appId)
        for (priv in arrayOf("su", "sudo", "agy-root", "agy-sys")) {
            val stale = File(bin, priv)
            if (stale.isFile) stale.delete()
        }
        val prefixTools = File(prefix, "bin").listFiles()
        val toolCount = prefixTools?.count { it.isFile } ?: 0
        val marker = File(bin, BRIDGE_MARKER)
        if (!force && markerMatches(marker, prefix, toolCount)) return
        prefixTools?.forEach { toolFile ->
            if (toolFile.isFile) {
                val name = toolFile.name
                if (name !in PRIVILEGE_SHIMS && name !in OPEN_URL_SHIMS && name != "node") {
                    writeBridge(File(bin, name), prefix, name, appId)
                }
            }
        }
        writeMarker(marker, prefix, toolCount)
    }

    private fun markerMatches(marker: File, prefix: File, toolCount: Int): Boolean {
        if (!marker.isFile) return false
        return try {
            FileInputStream(marker).use { input ->
                val buf = ByteArray(256)
                val n = input.read(buf)
                val content = if (n > 0) String(buf, 0, n, StandardCharsets.UTF_8) else ""
                content == markerContent(prefix, toolCount)
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun writeMarker(marker: File, prefix: File, toolCount: Int) {
        try {
            FileOutputStream(marker).use { out ->
                out.write(markerContent(prefix, toolCount).toByteArray(StandardCharsets.UTF_8))
            }
        } catch (e: IOException) {
            Log.w(TAG, "cannot write bridge marker $marker: ${e.message}")
        }
    }

    private fun markerContent(prefix: File, toolCount: Int): String =
        "$BRIDGE_FORMAT\n${prefix.absolutePath}\n$toolCount\n"

    private fun writeExecCleanShim(shim: File, prefix: File?, appId: String?) {
        val sb = StringBuilder()
        sb.append("#!/system/bin/sh\n")
        sb.append("# AGY glibc->Bionic clean exec trampoline with best-effort nice/ionice.\n")
        sb.append("if [ \"\$#\" -eq 0 ]; then\n")
        sb.append("  echo \"usage: agy-exec-clean <command> [args...]\" >&2\n")
        sb.append("  exit 64\n")
        sb.append("fi\n")
        sb.append("unset LD_PRELOAD LD_LIBRARY_PATH GCONV_PATH GLIBC_TUNABLES\n")
        if (prefix != null) {
            sb.append("PREFIX=").append(ShellQuote.quote(prefix.absolutePath)).append('\n')
        } else {
            sb.append("PREFIX=\"\${PREFIX:-\$(dirname \"\$0\")/../../usr}\"\n")
        }
        sb.append("AGY_APPLICATION_ID=").append(ShellQuote.quote(appId ?: "com.agy")).append('\n')
        sb.append("export PREFIX AGY_APPLICATION_ID\n")
        sb.append("export _AGY_EXEC_CLEAN=1\n")
        sb.append("export LD_LIBRARY_PATH=\"\$PREFIX/lib\"\n")
        sb.append("export PATH=\"\$PREFIX/bin:/system/bin\"\n")
        sb.append("export GODEBUG=\"netdns=cgo\"\n")
        sb.append("export TERM=\"xterm-256color\"\n")
        sb.append("export TERMINFO=\"\$PREFIX/share/terminfo\"\n")
        sb.append("export OPENSSL_CONF=\"\$PREFIX/etc/tls/openssl.cnf\"\n")
        appendTlsEnv(sb)
        sb.append("export GIT_CONFIG_NOSYSTEM=1\n")
        sb.append("export GIT_ATTR_NOSYSTEM=1\n")
        sb.append("export GIT_TEMPLATE_DIR=\"\$PREFIX/share/git-core/templates\"\n")
        sb.append("export GIT_EXEC_PATH=\"\$PREFIX/libexec/git-core\"\n")
        sb.append("export PAGER=\"cat\"\n")
        sb.append("_agy_prio_cache=\"\${TMPDIR:-\$PREFIX/tmp}/.agy-exec-prio\"\n")
        sb.append("_agy_use_nice=0\n")
        sb.append("_agy_use_ionice=0\n")
        sb.append("if [ -r \"\$_agy_prio_cache\" ]; then\n")
        sb.append("  read -r _agy_use_nice _agy_use_ionice < \"\$_agy_prio_cache\" 2>/dev/null || true\n")
        sb.append("else\n")
        sb.append("  if command -v nice >/dev/null 2>&1 && nice -n 10 true >/dev/null 2>&1; then _agy_use_nice=1; fi\n")
        sb.append("  if command -v ionice >/dev/null 2>&1 && ionice -c 2 -n 6 true >/dev/null 2>&1; then _agy_use_ionice=1; fi\n")
        sb.append("  mkdir -p \"\${TMPDIR:-\$PREFIX/tmp}\" 2>/dev/null || true\n")
        sb.append("  if printf '%s %s\\n' \"\$_agy_use_nice\" \"\$_agy_use_ionice\" > \"\$_agy_prio_cache.\$\$\" 2>/dev/null; then\n")
        sb.append("    mv -f \"\$_agy_prio_cache.\$\$\" \"\$_agy_prio_cache\" 2>/dev/null || rm -f \"\$_agy_prio_cache.\$\$\" 2>/dev/null || true\n")
        sb.append("  fi\n")
        sb.append("fi\n")
        sb.append("if [ \"\$_agy_use_nice\" = 1 ] && [ \"\$_agy_use_ionice\" = 1 ]; then\n")
        sb.append("  unset _agy_prio_cache _agy_use_nice _agy_use_ionice\n")
        sb.append("  exec nice -n 10 ionice -c 2 -n 6 \"\$@\"\n")
        sb.append("elif [ \"\$_agy_use_nice\" = 1 ]; then\n")
        sb.append("  unset _agy_prio_cache _agy_use_nice _agy_use_ionice\n")
        sb.append("  exec nice -n 10 \"\$@\"\n")
        sb.append("elif [ \"\$_agy_use_ionice\" = 1 ]; then\n")
        sb.append("  unset _agy_prio_cache _agy_use_nice _agy_use_ionice\n")
        sb.append("  exec ionice -c 2 -n 6 \"\$@\"\n")
        sb.append("fi\n")
        sb.append("unset _agy_prio_cache _agy_use_nice _agy_use_ionice\n")
        sb.append("exec \"\$@\"\n")
        writeScript(shim, sb.toString())
    }

    private fun writeOpenUrlShim(bridge: File, context: Context?) {
        val pkg = context?.packageName ?: "com.agy"
        val sb = StringBuilder()
        sb.append("#!/system/bin/sh\n")
        sb.append("# AGY URL opener shim (xdg-open / open / sensible-browser).\n")
        sb.append("unset LD_PRELOAD\n")
        sb.append("unset LD_LIBRARY_PATH\n")
        sb.append("unset GCONV_PATH GLIBC_TUNABLES\n")
        sb.append("URL=\"\$1\"\n")
        sb.append("[ -z \"\$URL\" ] && URL=\"\$2\"\n")
        sb.append("[ -z \"\$URL\" ] && exit 0\n")
        sb.append("echo \"AGY_OPEN_URL=\$URL\"\n")
        sb.append("echo \"ANTIGRAVITY_OPEN_URL: \$URL\"\n")
        sb.append("if [ -x /system/bin/am ]; then\n")
        sb.append("  /system/bin/am broadcast -a com.agy.ACTION_OPEN_URL -p $pkg --es url \"\$URL\" >/dev/null 2>&1 || true\n")
        sb.append("  /system/bin/am start -a android.intent.action.VIEW -d \"\$URL\" >/dev/null 2>&1 || true\n")
        sb.append("fi\n")
        sb.append("exit 0\n")
        writeScript(bridge, sb.toString())
    }

    private fun writeNodeBridge(bridge: File, context: Context?) {
        val appId = context?.packageName ?: "com.agy"
        val sb = StringBuilder()
        sb.append("#!/system/bin/sh\n")
        sb.append("# AGY dynamic bridge -> bionic \$PREFIX/bin/node\n")
        if (context != null) {
            val prefix = EnvInstaller.prefix(context)
            sb.append("PREFIX=").append(ShellQuote.quote(prefix.absolutePath)).append('\n')
        } else {
            sb.append("PREFIX=\"\${PREFIX:-\$(dirname \"\$0\")/../../usr}\"\n")
        }
        sb.append("AGY_APPLICATION_ID=").append(ShellQuote.quote(appId)).append('\n')
        sb.append("export PREFIX AGY_APPLICATION_ID\n")
        sb.append("unset LD_PRELOAD GCONV_PATH GLIBC_TUNABLES\n")
        sb.append("export LD_LIBRARY_PATH=\"\$PREFIX/lib\"\n")
        sb.append("export PATH=\"\$PREFIX/bin:/system/bin\"\n")
        sb.append("export GODEBUG=\"netdns=cgo\"\n")
        sb.append("export TERM=\"xterm-256color\"\n")
        sb.append("export TERMINFO=\"\$PREFIX/share/terminfo\"\n")
        sb.append("export OPENSSL_CONF=\"\$PREFIX/etc/tls/openssl.cnf\"\n")
        appendTlsEnv(sb)
        sb.append("export GIT_CONFIG_NOSYSTEM=1\n")
        sb.append("export GIT_ATTR_NOSYSTEM=1\n")
        sb.append("export GIT_TEMPLATE_DIR=\"\$PREFIX/share/git-core/templates\"\n")
        sb.append("export GIT_EXEC_PATH=\"\$PREFIX/libexec/git-core\"\n")
        sb.append("export PAGER=\"cat\"\n")
        sb.append("if [ -x \"\$PREFIX/bin/node\" ]; then\n")
        sb.append("  exec \"\$PREFIX/bin/node\" \"\$@\"\n")
        sb.append("else\n")
        sb.append("  echo \"node: not installed in this environment (run: pkg install nodejs-lts)\" >&2\n")
        sb.append("  exit 127\n")
        sb.append("fi\n")
        writeScript(bridge, sb.toString())
    }

    private fun appendTlsEnv(sb: StringBuilder) {
        sb.append("_agy_ca_base=\"\$PREFIX/etc/tls/cert.pem\"\n")
        sb.append("_agy_ca_dir=\"\${TMPDIR:-\$PREFIX/tmp}\"\n")
        sb.append("_agy_ca_combined=\"\$_agy_ca_dir/agy-ca-bundle.pem\"\n")
        sb.append("_agy_ca_extra=\"\${NODE_EXTRA_CA_CERTS:-\${REQUESTS_CA_BUNDLE:-}}\"\n")
        sb.append("_agy_ca_bundle=\"\$_agy_ca_base\"\n")
        sb.append("if [ -n \"\$_agy_ca_extra\" ] && [ -r \"\$_agy_ca_extra\" ] && [ \"\$_agy_ca_extra\" != \"\$_agy_ca_base\" ] && [ \"\$_agy_ca_extra\" != \"\$_agy_ca_combined\" ]; then\n")
        sb.append("  if [ -r \"\$_agy_ca_base\" ]; then\n")
        sb.append("    mkdir -p \"\$_agy_ca_dir\" 2>/dev/null || true\n")
        sb.append("    _agy_ca_stamp=\"\$_agy_ca_dir/agy-ca-bundle.src\"\n")
        sb.append("    if [ ! -s \"\$_agy_ca_combined\" ] || [ \"\$(cat \"\$_agy_ca_stamp\" 2>/dev/null)\" != \"\$_agy_ca_base:\$_agy_ca_extra\" ]; then\n")
        sb.append("      if { cat \"\$_agy_ca_base\"; printf '\\n'; cat \"\$_agy_ca_extra\"; } > \"\$_agy_ca_combined.tmp\" 2>/dev/null; then\n")
        sb.append("        mv -f \"\$_agy_ca_combined.tmp\" \"\$_agy_ca_combined\"\n")
        sb.append("        printf '%s' \"\$_agy_ca_base:\$_agy_ca_extra\" > \"\$_agy_ca_stamp\" 2>/dev/null || true\n")
        sb.append("      else\n")
        sb.append("        rm -f \"\$_agy_ca_combined.tmp\" 2>/dev/null || true\n")
        sb.append("      fi\n")
        sb.append("    fi\n")
        sb.append("    if [ -s \"\$_agy_ca_combined\" ]; then\n")
        sb.append("      _agy_ca_bundle=\"\$_agy_ca_combined\"\n")
        sb.append("    else\n")
        sb.append("      _agy_ca_bundle=\"\$_agy_ca_extra\"\n")
        sb.append("    fi\n")
        sb.append("  else\n")
        sb.append("    _agy_ca_bundle=\"\$_agy_ca_extra\"\n")
        sb.append("  fi\n")
        sb.append("  export REQUESTS_CA_BUNDLE=\"\$_agy_ca_bundle\"\n")
        sb.append("  export PIP_CERT=\"\$_agy_ca_bundle\"\n")
        sb.append("  export AWS_CA_BUNDLE=\"\$_agy_ca_bundle\"\n")
        sb.append("  export GRPC_DEFAULT_SSL_ROOTS_FILE_PATH=\"\$_agy_ca_bundle\"\n")
        sb.append("  export npm_config_cafile=\"\$_agy_ca_bundle\"\n")
        sb.append("fi\n")
        sb.append("export SSL_CERT_FILE=\"\$_agy_ca_bundle\"\n")
        sb.append("export CURL_CA_BUNDLE=\"\$_agy_ca_bundle\"\n")
        sb.append("export GIT_SSL_CAINFO=\"\$_agy_ca_bundle\"\n")
        sb.append("unset _agy_ca_base _agy_ca_dir _agy_ca_combined _agy_ca_extra _agy_ca_bundle _agy_ca_stamp\n")
    }

    private fun writeBridge(bridge: File, prefix: File, target: String, appId: String) {
        val p = ShellQuote.quote(prefix.absolutePath)
        val sb = StringBuilder()
        sb.append("#!/system/bin/sh\n")
        sb.append("# AGY bridge -> bionic \$PREFIX/bin/$target\n")
        sb.append("PREFIX=").append(p).append('\n')
        sb.append("AGY_APPLICATION_ID=").append(ShellQuote.quote(appId)).append('\n')
        sb.append("export PREFIX AGY_APPLICATION_ID\n")
        sb.append("unset LD_PRELOAD GCONV_PATH GLIBC_TUNABLES\n")
        sb.append("export LD_LIBRARY_PATH=\"\$PREFIX/lib\"\n")
        sb.append("export PATH=\"\$PREFIX/bin:/system/bin\"\n")
        sb.append("export GODEBUG=\"netdns=cgo\"\n")
        sb.append("export TERM=\"xterm-256color\"\n")
        sb.append("export TERMINFO=\"\$PREFIX/share/terminfo\"\n")
        sb.append("export OPENSSL_CONF=\"\$PREFIX/etc/tls/openssl.cnf\"\n")
        appendTlsEnv(sb)
        sb.append("export GIT_CONFIG_NOSYSTEM=1\n")
        sb.append("export GIT_ATTR_NOSYSTEM=1\n")
        sb.append("export GIT_TEMPLATE_DIR=\"\$PREFIX/share/git-core/templates\"\n")
        sb.append("export GIT_EXEC_PATH=\"\$PREFIX/libexec/git-core\"\n")
        sb.append("export PAGER=\"cat\"\n")
        if (target == "bash" || target == "sh") {
            sb.append("if [ -z \"\${BASH_ENV:-}\" ] && [ -r \"\$PREFIX/etc/profile.d/05-plugin-env.sh\" ]; then\n")
            sb.append("  export BASH_ENV=\"\$PREFIX/etc/profile.d/05-plugin-env.sh\"\n")
            sb.append("fi\n")
            if (target == "sh") {
                sb.append("if [ -z \"\${ENV:-}\" ] && [ -r \"\$PREFIX/etc/profile.d/05-plugin-env.sh\" ]; then\n")
                sb.append("  export ENV=\"\$PREFIX/etc/profile.d/05-plugin-env.sh\"\n")
                sb.append("fi\n")
                sb.append("_agy_secrets=\"\${AGY_PLUGIN_SECRETS_FILE:-\${XDG_CONFIG_HOME:-\${HOME:-\$(dirname \"\$PREFIX\")}/.config}/antigravity/plugin-secrets.json}\"\n")
                sb.append("if [ -r \"\$_agy_secrets\" ] && [ -x \"\$PREFIX/bin/python3\" ] && [ -f \"\$PREFIX/bin/agy-plugin-env\" ]; then\n")
                sb.append("  if { [ -z \"\${GH_TOKEN:-}\" ] && [ -z \"\${GITHUB_TOKEN:-}\" ]; } || { [ \"\${_AGY_GH_TOKEN_SOURCE:-}\" = \"plugin\" ] && [ \"\${AGY_ACCOUNT:-}\" != \"\${_AGY_GH_TOKEN_ACCOUNT:-}\" ]; }; then\n")
                sb.append("    eval \"\$(\"\$PREFIX/bin/python3\" -B \"\$PREFIX/bin/agy-plugin-env\" sh 2>/dev/null)\" || true\n")
                sb.append("  fi\n")
                sb.append("fi\n")
                sb.append("unset _agy_secrets\n")
            }
            sb.append("if [ -z \"\${GIT_CONFIG_COUNT:-}\" ] && [ -x \"\$PREFIX/bin/agy-git-credential\" ]; then\n")
            sb.append("  export GIT_CONFIG_COUNT=1\n")
            sb.append("  export GIT_CONFIG_KEY_0=\"credential.https://github.com.helper\"\n")
            sb.append("  export GIT_CONFIG_VALUE_0=\"\$PREFIX/bin/agy-git-credential\"\n")
            sb.append("fi\n")
        } else if (target == "gh" || target == "git") {
            if (target == "git") {
                sb.append("if [ -z \"\${GIT_CONFIG_COUNT:-}\" ] && [ -x \"\$PREFIX/bin/agy-git-credential\" ]; then\n")
                sb.append("  export GIT_CONFIG_COUNT=1\n")
                sb.append("  export GIT_CONFIG_KEY_0=\"credential.https://github.com.helper\"\n")
                sb.append("  export GIT_CONFIG_VALUE_0=\"\$PREFIX/bin/agy-git-credential\"\n")
                sb.append("fi\n")
            }
            sb.append("_agy_secrets=\"\${AGY_PLUGIN_SECRETS_FILE:-\${XDG_CONFIG_HOME:-\${HOME:-\$(dirname \"\$PREFIX\")}/.config}/antigravity/plugin-secrets.json}\"\n")
            sb.append("if [ -x \"\$PREFIX/bin/$target\" ] && [ -r \"\$_agy_secrets\" ] && [ -x \"\$PREFIX/bin/python3\" ] && [ -f \"\$PREFIX/bin/agy-plugin-env\" ]; then\n")
            sb.append("  if { [ -z \"\${GH_TOKEN:-}\" ] && [ -z \"\${GITHUB_TOKEN:-}\" ]; } || [ \"\${AGY_ACCOUNT:-}\" != \"\${_AGY_GH_TOKEN_ACCOUNT:-}\" ]; then\n")
            sb.append("    exec \"\$PREFIX/bin/python3\" -B \"\$PREFIX/bin/agy-plugin-env\" exec -- \"\$PREFIX/bin/$target\" \"\$@\"\n")
            sb.append("  fi\n")
            sb.append("fi\n")
            sb.append("unset _agy_secrets\n")
        }
        sb.append("if [ -x \"\$PREFIX/bin/$target\" ]; then\n")
        if (target == "bash" || target == "sh") {
            sb.append("  if [ -z \"\${_AGY_EXEC_CLEAN:-}\" ] && [ -x \"\$(dirname \"\$0\")/agy-exec-clean\" ]; then\n")
            sb.append("    exec \"\$(dirname \"\$0\")/agy-exec-clean\" \"\$PREFIX/bin/$target\" \"\$@\"\n")
            sb.append("  fi\n")
        }
        sb.append("  exec \"\$PREFIX/bin/$target\" \"\$@\"\n")
        sb.append("else\n")
        sb.append("  exec /system/bin/sh \"\$@\"\n")
        sb.append("fi\n")
        writeScript(bridge, sb.toString())
    }

    private fun writeScript(bridge: File, script: String) {
        try {
            FileOutputStream(bridge).use { it.write(script.toByteArray(StandardCharsets.UTF_8)) }
        } catch (e: IOException) {
            Log.w(TAG, "cannot write bridge $bridge: ${e.message}")
            return
        }
        bridge.setReadable(true, false)
        bridge.setExecutable(true, false)
        try {
            Os.chmod(bridge.absolutePath, 493) // 0755
        } catch (_: Throwable) {
        }
    }
}
