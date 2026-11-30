package io.github.chris1989sys.dienstzeittracker.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityHistoryBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemShiftBinding
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import kotlinx.coroutines.launch

/** Liste aller gespeicherten Schichten, neueste zuerst. */
class HistoryActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val adapter = ShiftAdapter()
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                shiftRepository.history.collect { shifts ->
                    adapter.submitList(shifts)
                    binding.emptyText.isVisible = shifts.isEmpty()
                }
            }
        }
    }

    private class ShiftAdapter : ListAdapter<Shift, ShiftAdapter.Holder>(Diff) {

        class Holder(val binding: ItemShiftBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemShiftBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val shift = getItem(position)
            val context = holder.itemView.context
            val end = shift.endMillis ?: shift.startMillis
            val duration = end - shift.startMillis

            holder.binding.dateText.text = ShiftFormat.date(shift.startMillis)
            holder.binding.timeText.text = context.getString(
                if (ShiftFormat.isSameDay(shift.startMillis, end)) R.string.history_time else R.string.history_time_next_day,
                ShiftFormat.time(shift.startMillis),
                ShiftFormat.time(end),
            )
            holder.binding.durationText.text = context.getString(
                R.string.history_duration,
                ShiftMath.formatDuration(duration),
                ShiftMath.percent(duration),
            )
            holder.binding.pannenText.text = context.getString(R.string.history_pannen, shift.pannen)
            holder.binding.autoText.isVisible = shift.autoEnded
        }

        private object Diff : DiffUtil.ItemCallback<Shift>() {
            override fun areItemsTheSame(oldItem: Shift, newItem: Shift) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Shift, newItem: Shift) = oldItem == newItem
        }
    }
}
