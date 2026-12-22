package com.oabsh.xrayclient

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private lateinit var connectButton: Button
    private lateinit var addButton: Button
    private lateinit var deleteButton: Button
    private lateinit var statusText: TextView
    private lateinit var serverText: TextView
    private lateinit var profileSpinner: Spinner

    private lateinit var store: ProfileStore
    private var profiles: List<Profile> = emptyList()

    /**
     * VpnService.prepare() returns an Intent the first time, which shows Android's system
     * consent dialog. Once approved it returns null and we can start directly.
     */
    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startTunnel()
        } else {
            statusText.setText(R.string.status_permission_denied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        connectButton = findViewById(R.id.connectButton)
        addButton = findViewById(R.id.addButton)
        deleteButton = findViewById(R.id.deleteButton)
        statusText = findViewById(R.id.statusText)
        serverText = findViewById(R.id.serverText)
        profileSpinner = findViewById(R.id.profileSpinner)

        store = ProfileStore(this)
        refreshProfiles()

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                store.select(pos)
                showSelectedServer()
            }

            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }

        connectButton.setOnClickListener {
            if (XrayVpnService.isRunning) stopTunnel() else requestPermissionThenStart()
        }
        addButton.setOnClickListener { promptForCode() }
        addButton.setOnLongClickListener { promptForLink(); true }
        deleteButton.setOnClickListener { deleteSelected() }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    // ---- profiles ----

    private fun refreshProfiles() {
        profiles = store.load()
        val names = if (profiles.isEmpty()) listOf(getString(R.string.no_server))
                    else profiles.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        profileSpinner.adapter = adapter
        if (profiles.isNotEmpty()) {
            profileSpinner.setSelection(store.selectedIndex().coerceIn(0, profiles.size - 1))
        }
        showSelectedServer()
    }

    private fun showSelectedServer() {
        val p = store.selected()
        serverText.text =
            if (p == null) getString(R.string.add_server_prompt)
            else getString(R.string.server_line, p.address, p.port)
    }

    /**
     * The normal way in: the owner hands out a short code, this exchanges it for a profile.
     * Long-pressing the button still opens the raw-link dialog, which is useful for
     * debugging but not something an ordinary user needs.
     */
    private fun promptForCode() {
        val input = EditText(this).apply {
            hint = getString(R.string.code_hint)
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            // The dash is punctuation, not data. Insert it as they type so the field
            // always looks like the code they were given, however they type it.
            addTextChangedListener(object : android.text.TextWatcher {
                private var editing = false
                override fun afterTextChanged(s: android.text.Editable) {
                    if (editing) return
                    editing = true
                    val raw = s.toString().uppercase()
                        .filter { it.isLetterOrDigit() }
                        .take(8)
                    val formatted =
                        if (raw.length > 4) "${raw.substring(0, 4)}-${raw.substring(4)}" else raw
                    if (s.toString() != formatted) s.replace(0, s.length, formatted)
                    editing = false
                }

                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) = Unit
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) = Unit
            })
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.enter_code)
            .setMessage(R.string.code_explain)
            .setView(input)
            .setPositiveButton(R.string.redeem) { _, _ -> redeem(input.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun redeem(code: String) {
        statusText.setText(R.string.redeeming)
        addButton.isEnabled = false
        // Plain thread rather than pulling in coroutines for one network call.
        Thread {
            val result = runCatching { Provisioning.redeem(code) }
            runOnUiThread {
                addButton.isEnabled = true
                result.onSuccess { profile ->
                    store.add(profile)
                    if (!XrayVpnService.isRunning) {
                        val list = store.load()
                        val idx = list.indexOfFirst {
                            it.address == profile.address && it.uuid == profile.uuid
                        }
                        if (idx >= 0) store.select(idx)
                    }
                    refreshProfiles()
                    toast(getString(R.string.added, profile.name))
                }.onFailure { e ->
                    toast(e.message ?: getString(R.string.bad_link))
                }
                refreshUi()
            }
        }.start()
    }

    private fun promptForLink() {
        val input = EditText(this).apply {
            hint = "vless://..."
            setSingleLine(false)
            maxLines = 4
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.add_from_link)
            .setView(input)
            .setPositiveButton(R.string.add) { _, _ ->
                val text = input.text.toString()
                try {
                    val profile = VlessUri.parse(text)
                    store.add(profile)
                    // Only switch to the new profile if nothing is connected. Switching the
                    // selection mid-tunnel would make the UI claim a server that isn't the
                    // one actually carrying traffic.
                    if (!XrayVpnService.isRunning) {
                        val list = store.load()
                        val idx = list.indexOfFirst {
                            it.address == profile.address && it.uuid == profile.uuid
                        }
                        if (idx >= 0) store.select(idx)
                    }
                    refreshProfiles()
                    toast(getString(R.string.added, profile.name))
                } catch (e: VlessUri.ParseError) {
                    toast(e.message ?: getString(R.string.bad_link))
                } catch (e: Exception) {
                    toast(getString(R.string.bad_link))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteSelected() {
        if (profiles.size <= 1) {
            toast(getString(R.string.cannot_delete_last))
            return
        }
        if (XrayVpnService.isRunning) {
            toast(getString(R.string.disconnect_first))
            return
        }
        val idx = profileSpinner.selectedItemPosition
        val name = profiles.getOrNull(idx)?.name ?: return
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.confirm_delete, name))
            .setPositiveButton(R.string.delete) { _, _ ->
                store.remove(idx)
                refreshProfiles()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- tunnel ----

    private fun requestPermissionThenStart() {
        val intent = VpnService.prepare(this)
        if (intent != null) vpnPermission.launch(intent) else startTunnel()
    }

    private fun startTunnel() {
        statusText.setText(R.string.status_connecting)
        startService(
            Intent(this, XrayVpnService::class.java).setAction(XrayVpnService.ACTION_START)
        )
        connectButton.postDelayed({ refreshUi() }, 1200)
    }

    private fun stopTunnel() {
        startService(
            Intent(this, XrayVpnService::class.java).setAction(XrayVpnService.ACTION_STOP)
        )
        connectButton.postDelayed({ refreshUi() }, 600)
    }

    private fun refreshUi() {
        val running = XrayVpnService.isRunning
        val hasServer = profiles.isNotEmpty()
        connectButton.setText(if (running) R.string.disconnect else R.string.connect)
        statusText.setText(if (running) R.string.status_connected else R.string.status_disconnected)
        // Nothing to connect to until a code has been redeemed.
        connectButton.isEnabled = running || hasServer
        // Changing servers mid-connection would silently do nothing until reconnect.
        profileSpinner.isEnabled = !running && hasServer
        deleteButton.isEnabled = !running && hasServer

        // While connected, the spinner must show the profile the tunnel is really using,
        // not whatever happens to be selected in storage.
        if (running) {
            XrayVpnService.activeProfileName?.let { active ->
                val idx = profiles.indexOfFirst { it.name == active }
                if (idx >= 0 && profileSpinner.selectedItemPosition != idx) {
                    profileSpinner.setSelection(idx)
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
