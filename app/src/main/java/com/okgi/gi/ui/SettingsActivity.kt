package com.okgi.gi.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.okgi.gi.core.GiConfig
import com.okgi.gi.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val cfg = GiConfig.get()
        binding.etThreshold.setText(cfg.templateThreshold.toString())
        binding.etClickDelay.setText(cfg.clickDelayMs.toString())
        binding.etLoopInterval.setText(cfg.loopIntervalMs.toString())
        binding.etCombat.setText(cfg.combatSequence)
        binding.etDungeonRuns.setText(cfg.dungeonRuns.toString())
        binding.cbDouble.isChecked = cfg.doubleResin
        binding.cbPick.isChecked = cfg.enableAutoPick
        binding.cbDialog.isChecked = cfg.enableAutoDialog
        binding.cbYolo.isChecked = cfg.useYolo

        binding.btnSave.setOnClickListener {
            val th = binding.etThreshold.text.toString().toDoubleOrNull()
            if (th == null || th < 0.3 || th > 0.99) {
                Toast.makeText(this, "阈值需在 0.3 - 0.99", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            cfg.templateThreshold = th
            cfg.clickDelayMs = binding.etClickDelay.text.toString().toIntOrNull() ?: 120
            cfg.loopIntervalMs = binding.etLoopInterval.text.toString().toIntOrNull() ?: 400
            cfg.combatSequence = binding.etCombat.text.toString().ifBlank { "1EQ2EQ3EQ4EQ" }
            cfg.dungeonRuns = binding.etDungeonRuns.text.toString().toIntOrNull() ?: 4
            cfg.doubleResin = binding.cbDouble.isChecked
            cfg.enableAutoPick = binding.cbPick.isChecked
            cfg.enableAutoDialog = binding.cbDialog.isChecked
            cfg.useYolo = binding.cbYolo.isChecked
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnBack.setOnClickListener { finish() }
    }
}