package be.bendardenne.jellyfin.aaos.settings

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.util.Log
import android.view.View
import androidx.concurrent.futures.await
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import be.bendardenne.jellyfin.aaos.JellyfinMediaLibrarySessionCallback.Companion.LOGOUT_COMMAND
import be.bendardenne.jellyfin.aaos.JellyfinMusicService
import be.bendardenne.jellyfin.aaos.SharkMarmaladeConstants.LOG_MARKER
import kotlinx.coroutines.launch
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import be.bendardenne.jellyfin.aaos.R
import be.bendardenne.jellyfin.aaos.signin.SignInActivity
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SettingsFragment : PreferenceFragmentCompat() {

    private lateinit var viewModel: SettingsFragmentViewModel

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        viewModel = ViewModelProvider(this)[SettingsFragmentViewModel::class.java]
        val version = findPreference<Preference>("version")
        version?.summary = viewModel.versionString()

        findPreference<Preference>("server_url")?.summary = viewModel.serverUrl()
        findPreference<Preference>("username")?.summary = viewModel.username()

        val uploadLogs = findPreference<Preference>("upload_logs")
        uploadLogs?.onPreferenceClickListener = Preference.OnPreferenceClickListener { pref ->
            viewModel.sendLogs()
            true
        }

        val logout = findPreference<Preference>("logout")
        logout?.onPreferenceClickListener = Preference.OnPreferenceClickListener { pref ->
            logout()
            true
        }

        findPreference<SwitchPreferenceCompat>("offline_enabled")?.let { enabled ->
            enabled.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                // Turning it on asks for confirmation first, see confirmOfflineDownload.
                if (value == true) {
                    confirmOfflineDownload(enabled)
                    false
                } else {
                    true
                }
            }
        }

        val offlineSync = findPreference<Preference>("offline_sync")
        offlineSync?.onPreferenceClickListener = Preference.OnPreferenceClickListener { pref ->
            viewModel.syncOfflineLibrary()
            true
        }
    }

    /**
     * Shows what would be downloaded and turns the [preference] on if the user agrees.
     */
    private fun confirmOfflineDownload(preference: SwitchPreferenceCompat) {
        val context = requireContext()
        val summary = preference.summary

        // Prevents further clicks while the library is read.
        preference.isEnabled = false
        preference.setSummary(R.string.offline_preview_loading)

        lifecycleScope.launch {
            val preview = try {
                viewModel.previewOfflineLibrary()
            } catch (e: Exception) {
                Log.w(LOG_MARKER, "Failed to preview the offline library", e)
                null
            }

            preference.isEnabled = true
            preference.summary = summary

            if (preview == null) {
                view?.let { Snackbar.make(it, R.string.offline_preview_failed, Snackbar.LENGTH_LONG).show() }
                return@launch
            }

            val size = Formatter.formatShortFileSize(context, preview.bytes)
            val free = Formatter.formatShortFileSize(context, preview.freeBytes)
            val message = if (preview.tracks < preview.totalTracks) {
                getString(
                    R.string.offline_confirm_message_partial,
                    preview.tracks, preview.totalTracks, size, free
                )
            } else {
                getString(R.string.offline_confirm_message, preview.tracks, size, free)
            }

            AlertDialog.Builder(context)
                .setTitle(R.string.offline_confirm_title)
                .setMessage(message)
                .setPositiveButton(R.string.offline_confirm_positive) { _, _ ->
                    preference.isChecked = true
                }
                .setNegativeButton(R.string.offline_confirm_negative, null)
                .show()
        }
    }

    private fun logout() {
        val appContext = requireContext().applicationContext
        val token = SessionToken(appContext, ComponentName(appContext, JellyfinMusicService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()

        lifecycleScope.launch {
            try {
                val controller = future.await()
                // Stops playback and clears the play queue.
                controller.sendCustomCommand(SessionCommand(LOGOUT_COMMAND, Bundle()), Bundle()).await()
                controller.release()
            } catch (e: Exception) {
                Log.w(LOG_MARKER, "Failed to stop playback on logout", e)
            }
            viewModel.logout()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        viewModel.logUploadStatus.observe(viewLifecycleOwner) { status ->
            Snackbar.make(view, status, Snackbar.LENGTH_LONG).show()
        }

        viewModel.offlineStatus.observe(viewLifecycleOwner) { status ->
            val used = Formatter.formatShortFileSize(requireContext(), status.bytes)
            findPreference<Preference>("offline_sync")?.summary =
                getString(R.string.offline_status, status.downloaded, status.total, used)
        }
        viewModel.observeOfflineStatus()

        viewModel.logoutStatus.observe(viewLifecycleOwner) { loggedOut ->
            if (loggedOut) {
                Snackbar.make(view, R.string.logged_out, Snackbar.LENGTH_LONG).show()
                val intent = Intent(requireContext(), SignInActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                requireContext().startActivity(intent)
                requireActivity().finish()
            }
        }
    }
}
