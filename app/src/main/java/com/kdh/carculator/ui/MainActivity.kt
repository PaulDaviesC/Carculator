package com.kdh.carculator.ui

import android.content.Intent
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.kdh.carculator.R
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.databinding.ActivityMainBinding
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseRepository
import com.kdh.carculator.repo.SettingsRepository
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import com.kdh.carculator.util.VoiceExpenseParser

class MainActivity : BaseDrawerActivity() {
    private var pendingVoiceId: String? = null
    private var explainingVoice = false
    private val recognizeSpeech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val draftId = pendingVoiceId
        pendingVoiceId = null
        invalidateOptionsMenu()
        if (draftId != null && result.resultCode == RESULT_OK) {
            val text = try {
                result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            } catch (_: RuntimeException) {
                null
            }
            if (!text.isNullOrBlank() && text.length <= VoiceExpenseParser.MAX_TRANSCRIPT_LENGTH) {
                startActivity(AddExpenseActivity.voiceIntent(this, draftId, text))
            } else {
                Toast.makeText(this, R.string.voice_no_result, Toast.LENGTH_LONG).show()
            }
        } else if (draftId != null && result.resultCode != RESULT_CANCELED) {
            Toast.makeText(this, R.string.voice_no_result, Toast.LENGTH_LONG).show()
        }
    }
    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: CarRepository
    private lateinit var expRepo: ExpenseRepository
    private lateinit var settingsRepo: SettingsRepository
    private var currency: String = "INR"
    private var nf: NumberFormat = NumberFormat.getCurrencyInstance(Locale.getDefault())

    private val adapter = CarAdapter { car ->
        val i = Intent(this, CarDetailActivity::class.java)
        i.putExtra("carId", car.id)
        startActivity(i)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        pendingVoiceId = savedInstanceState?.getString("pendingVoiceId")
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = CarRepository(this)
        expRepo = ExpenseRepository(this)
        settingsRepo = SettingsRepository(this)
        binding.recyclerCars.adapter = adapter

        binding.fabAddCar.setOnClickListener {
            startActivity(Intent(this, AddCarActivity::class.java))
        }

        lifecycleScope.launch {
            val s = settingsRepo.get()
            currency = s?.currencyCode ?: "INR"
            nf.currency = java.util.Currency.getInstance(currency)

            launch {
                repo.observeCars().collectLatest { cars ->
                    adapter.submitList(cars)
                    binding.emptyState.visibility = if (cars.isEmpty()) View.VISIBLE else View.GONE
                    binding.recyclerCars.visibility = if (cars.isEmpty()) View.GONE else View.VISIBLE
                }
            }

            launch {
                expRepo.observeCostPerUnitForAllCars().collect { rows ->
                    val map = rows
                        .filter { it.currencyCode == currency }
                        .associate { row ->
                            val text = nf.format(row.costPerUnitMinor / 100.0) + " / ${row.unit}"
                            row.carId to text
                        }
                    adapter.updateCpuMap(map)
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_voice_expense)?.isEnabled = pendingVoiceId == null && !explainingVoice
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_voice_expense -> {
            if (pendingVoiceId == null && !explainingVoice) {
                val prefs = getSharedPreferences("voice_entry", MODE_PRIVATE)
                if (prefs.getBoolean("provider_explained", false)) {
                    launchRecognition()
                } else {
                    explainingVoice = true
                    invalidateOptionsMenu()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.voice_add_expense)
                        .setMessage(R.string.voice_provider_explanation)
                        .setPositiveButton(R.string.voice_continue) { _, _ ->
                            prefs.edit().putBoolean("provider_explained", true).apply()
                            launchRecognition()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .setOnDismissListener {
                            explainingVoice = false
                            invalidateOptionsMenu()
                        }
                        .show()
                }
            }
            true
        }
        R.id.action_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun launchRecognition() {
        if (pendingVoiceId != null) return
        pendingVoiceId = UUID.randomUUID().toString()
        invalidateOptionsMenu()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_example))
        try {
            recognizeSpeech.launch(intent)
        } catch (_: ActivityNotFoundException) {
            recognitionUnavailable()
        } catch (_: SecurityException) {
            recognitionUnavailable()
        }
    }

    private fun recognitionUnavailable() {
        pendingVoiceId = null
        invalidateOptionsMenu()
        Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_LONG).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingVoiceId", pendingVoiceId)
        super.onSaveInstanceState(outState)
    }
}

private object CarDiff : DiffUtil.ItemCallback<Car>() {
    override fun areItemsTheSame(oldItem: Car, newItem: Car) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: Car, newItem: Car) = oldItem == newItem
}

private class CarAdapter(val onClick: (Car) -> Unit) : ListAdapter<Car, CarVH>(CarDiff) {
    private var cpuByCarId: Map<String, String> = emptyMap()

    fun updateCpuMap(newMap: Map<String, String>) {
        cpuByCarId = newMap
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CarVH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_car_row, parent, false)
        return CarVH(view, onClick)
    }

    override fun onBindViewHolder(holder: CarVH, position: Int) {
        val car = getItem(position)
        holder.bind(car, cpuByCarId[car.id])
    }
}

private class CarVH(itemView: View, val onClick: (Car) -> Unit) : RecyclerView.ViewHolder(itemView) {
    private val tvReg: TextView = itemView.findViewById(R.id.tvReg)
    private val tvName: TextView = itemView.findViewById(R.id.tvName)
    private val chipCpu: Chip = itemView.findViewById(R.id.chipCpu)
    private val tvDistance: TextView? = itemView.findViewById(R.id.tvDistance)

    fun bind(car: Car, cpuText: String?) {
        tvReg.text = car.registrationNumber
        tvName.text = car.name ?: ""
        chipCpu.text = cpuText ?: "—"
        tvDistance?.text = ""
        itemView.setOnClickListener { onClick(car) }
    }
}
