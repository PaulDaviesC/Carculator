package com.kdh.carculator.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.kdh.carculator.R
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.databinding.ActivityOdometerHistoryBinding
import com.kdh.carculator.databinding.ItemOdometerRowBinding
import com.kdh.carculator.repo.OdometerRepository
import com.kdh.carculator.repo.SettingsRepository
import com.kdh.carculator.util.Formatters
import kotlinx.coroutines.launch

/** Odometer readings for one car, newest first, with delete as the undo for a wrong reading. No edit. */
class OdometerHistoryActivity : BaseDrawerActivity() {
    private lateinit var binding: ActivityOdometerHistoryBinding
    private lateinit var repo: OdometerRepository
    private var unit = DistanceUnit.KM
    private var confirmDialog: AlertDialog? = null
    private val adapter = ReadingAdapter({ unit }, ::confirmDelete)

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        binding = ActivityOdometerHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val carId = intent.getStringExtra("carId") ?: run { finish(); return }
        repo = OdometerRepository(this)
        supportActionBar?.title = getString(R.string.odometer_history)
        binding.rvReadings.layoutManager = LinearLayoutManager(this)
        binding.rvReadings.adapter = adapter
        lifecycleScope.launch {
            unit = SettingsRepository(this@OdometerHistoryActivity).get()?.distanceUnit ?: DistanceUnit.KM
            repo.observeForCar(carId).collect { readings ->
                adapter.submitList(readings)
                binding.tvEmpty.visibility = if (readings.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun confirmDelete(log: OdometerLog) {
        val value = Formatters.formatDistance(log.readingMeters, unit)
        val message = if (log.note == AddCarActivity.INITIAL_NOTE) {
            getString(R.string.odometer_delete_initial_confirm, value)
        } else {
            getString(R.string.odometer_delete_confirm, value, Formatters.formatDateTime(log.readingAtEpochMs))
        }
        confirmDialog?.dismiss()
        confirmDialog = AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _, _ -> lifecycleScope.launch { repo.delete(log) } }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onDestroy() {
        confirmDialog?.dismiss()
        super.onDestroy()
    }
}

private class ReadingAdapter(
    private val unit: () -> DistanceUnit,
    private val onDelete: (OdometerLog) -> Unit
) : ListAdapter<OdometerLog, ReadingAdapter.Holder>(object : DiffUtil.ItemCallback<OdometerLog>() {
    override fun areItemsTheSame(oldItem: OdometerLog, newItem: OdometerLog) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: OdometerLog, newItem: OdometerLog) = oldItem == newItem
}) {
    class Holder(val binding: ItemOdometerRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemOdometerRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val log = getItem(position)
        val context = holder.binding.root.context
        val value = Formatters.formatDistance(log.readingMeters, unit())
        val source = context.getString(when {
            log.note == AddCarActivity.INITIAL_NOTE -> R.string.odometer_source_initial
            log.source == "VOICE" -> R.string.odometer_source_voice
            else -> R.string.odometer_source_manual
        })
        holder.binding.tvReading.text = value
        holder.binding.tvMeta.text = context.getString(R.string.odometer_row_meta,
            Formatters.formatDateTime(log.readingAtEpochMs), source)
        holder.binding.btnDeleteReading.contentDescription = context.getString(R.string.odometer_delete, value)
        holder.binding.btnDeleteReading.setOnClickListener { onDelete(log) }
    }
}
