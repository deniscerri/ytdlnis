package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.DialogInterface
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConfigureDownloadBottomSheetDialog(private val currentDownloadItem: DownloadItem, private val listener: OnDownloadItemUpdateListener) : BottomSheetDialogFragment() {
    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager2: ViewPager2
    private lateinit var fragmentAdapter : DownloadFragmentAdapter
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var commandTemplateViewModel: CommandTemplateViewModel
    private lateinit var behavior: BottomSheetBehavior<View>
    private lateinit var onDownloadItemUpdateListener: OnDownloadItemUpdateListener
    private lateinit var sharedPreferences : SharedPreferences
    private var incognito: Boolean = currentDownloadItem.incognito
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        commandTemplateViewModel = ViewModelProvider(requireActivity())[CommandTemplateViewModel::class.java]
        onDownloadItemUpdateListener = listener
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val behavior = BottomSheetBehavior.from(view.parent as View)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    @SuppressLint("RestrictedApi")
    override fun setupDialog(dialog: Dialog, style: Int) {
        super.setupDialog(dialog, style)
        val view = LayoutInflater.from(context).inflate(R.layout.configure_download_bottom_sheet, null)
        dialog.setContentView(view)
        dialog.window?.navigationBarColor = SurfaceColors.SURFACE_1.getColor(requireActivity())
        dialog.setOnShowListener {
            behavior = BottomSheetBehavior.from(view.parent as View)
            val displayMetrics = DisplayMetrics()
            requireActivity().windowManager.defaultDisplay.getMetrics(displayMetrics)
            if(resources.getBoolean(R.bool.isTablet) || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE){
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.peekHeight = displayMetrics.heightPixels
            }
        }

        tabLayout = view.findViewById(R.id.download_tablayout)
        viewPager2 = view.findViewById(R.id.download_viewpager)
        viewPager2.isUserInputEnabled = sharedPreferences.getBoolean("swipe_gestures_download_card", true)

        (viewPager2.getChildAt(0) as? RecyclerView)?.apply {
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }


        fragmentAdapter = DownloadFragmentAdapter(
            parentFragmentManager,
            lifecycle,
            null,
            currentDownloadItem,
            isIncognito = incognito
        )
        viewPager2.isSaveFromParentEnabled = false
        fragmentAdapter.attach(this, view, tabLayout, viewPager2, commandTemplateViewModel)
        fragmentAdapter.audioOnly = currentDownloadItem.allFormats.isNotEmpty() && currentDownloadItem.allFormats.none { !it.format_note.contains("audio") }
        viewPager2.setPageTransformer(BackgroundToForegroundPageTransformer())
        lifecycleScope.launch {
            fragmentAdapter.commandTemplates = withContext(Dispatchers.IO) { commandTemplateViewModel.getTotalNumber(fragmentAdapter.engine) }
            fragmentAdapter.refreshDimming()
            fragmentAdapter.select(currentDownloadItem.type)
        }

        val ok = view.findViewById<Button>(R.id.bottom_sheet_ok)
        ok!!.setOnClickListener {
            fragmentAdapter.cannotDownloadReason(viewPager2.currentItem)?.let {
                Snackbar.make(view, it, Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val item = getDownloadItem()
            onDownloadItemUpdateListener.onDownloadItemUpdate(item)
            dismiss()
        }

        val link = view.findViewById<Button>(R.id.bottom_sheet_link)
        link.text = currentDownloadItem.url
        link.setOnClickListener{
            UiUtil.openLinkIntent(requireContext(), currentDownloadItem.url)
        }
        link.setOnLongClickListener{
            UiUtil.copyLinkToClipBoard(requireContext(), currentDownloadItem.url)
            true
        }

        val incognitoBtn = view.findViewById<Button>(R.id.bottomsheet_incognito)
        incognitoBtn.alpha = if (incognito) 1f else 0.3f
        incognitoBtn.setOnClickListener {
            if (incognito) {
                it.alpha = 0.3f
            }else{
                it.alpha = 1f
            }

            incognito = !incognito
            fragmentAdapter.isIncognito = incognito
            val onOff = if (incognito) getString(R.string.ok) else getString(R.string.disabled)
            Snackbar.make(incognitoBtn, "${getString(R.string.incognito)}: $onOff", Snackbar.LENGTH_SHORT).show()
        }


    }

    private fun getDownloadItem() : DownloadItem = fragmentAdapter.getDownloadItem(viewPager2.currentItem)


    interface OnDownloadItemUpdateListener {
        fun onDownloadItemUpdate(item: DownloadItem)
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        //returnPreviousState();
        cleanUp()
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        cleanUp()
    }


    private fun cleanUp(){
        kotlin.runCatching {
            parentFragmentManager.beginTransaction().remove(parentFragmentManager.findFragmentByTag("configureDownloadSingleSheet")!!).commit()
            parentFragmentManager.beginTransaction().apply {
                fragmentAdapter.fragments.filter { it.isAdded }.forEach { remove(it) }
            }.commit()
        }
    }


    companion object {
        /** Edits a queued or processing item, unless the sheet is already open. */
        fun showFor(item: DownloadItem, listener: OnDownloadItemUpdateListener, fragmentManager: FragmentManager) {
            if (fragmentManager.findFragmentByTag("configureDownloadSingleSheet") != null) return
            ConfigureDownloadBottomSheetDialog(item, listener).show(fragmentManager, "configureDownloadSingleSheet")
        }
    }
}
