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
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.isVisible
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
import com.deniscerri.ytdl.database.viewmodel.FormatViewModel
import com.deniscerri.ytdl.util.FloatingNavUtil
import com.deniscerri.ytdl.util.GlassBackdrop
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConfigureDownloadBottomSheetDialog(private val _item: DownloadItem? = null, private val listener: OnDownloadItemUpdateListener? = null) : BottomSheetDialogFragment() {
    private lateinit var currentDownloadItem: DownloadItem
    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager2: ViewPager2
    private lateinit var fragmentAdapter : DownloadFragmentAdapter
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var commandTemplateViewModel: CommandTemplateViewModel
    private lateinit var behavior: BottomSheetBehavior<View>
    private lateinit var sharedPreferences : SharedPreferences
    private var incognito: Boolean = _item?.incognito == true
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        commandTemplateViewModel = ViewModelProvider(requireActivity())[CommandTemplateViewModel::class.java]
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
        // YTindir: made again without its item (the screen was turned): it closes, the list under it stays
        if (_item == null) {
            dismiss()
            return
        }
        currentDownloadItem = _item
        val view = LayoutInflater.from(context).inflate(R.layout.configure_download_bottom_sheet, null)
        dialog.setContentView(view)
        // YTindir: the glass card's look, the cover blurred behind its top
        val backdrop = GlassBackdrop(requireContext()).also { view.background = it }
        backdrop.load(currentDownloadItem.thumb)
        dialog.window?.navigationBarColor = ContextCompat.getColor(requireContext(), R.color.glass_sheet_bg)
        dialog.setOnShowListener {
            // YTindir: shown just as the screen was turned: this one is gone already
            if (!isAdded) return@setOnShowListener
            behavior = BottomSheetBehavior.from(view.parent as View)
            FloatingNavUtil.styleGlassSheet(view.parent as? View, view)
            val displayMetrics = DisplayMetrics()
            requireActivity().windowManager.defaultDisplay.getMetrics(displayMetrics)
            if(resources.getBoolean(R.bool.isTablet) || resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE){
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.peekHeight = displayMetrics.heightPixels
            } else {
                // YTindir: the whole card, under the app's top bar
                behavior.skipCollapsed = true
                behavior.maxHeight = FloatingNavUtil.glassSheetMaxHeight(requireActivity())
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                (view.parent as? View)?.requestLayout()
            }
        }

        tabLayout = view.findViewById(R.id.download_tablayout)
        viewPager2 = view.findViewById(R.id.download_viewpager)
        viewPager2.isUserInputEnabled = sharedPreferences.getBoolean("swipe_gestures_download_card", true)

        (viewPager2.getChildAt(0) as? RecyclerView)?.apply {
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }


        var commandTemplateNr = 0
        lifecycleScope.launch{
            withContext(Dispatchers.IO){
                commandTemplateNr = commandTemplateViewModel.getTotalNumber()
                if(commandTemplateNr <= 0){
                    (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.isClickable = true
                    (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.alpha = 0.3f
                }
            }
        }

        //check if the item has formats and its audio-only
        val isAudioOnly = currentDownloadItem.allFormats.isNotEmpty() && currentDownloadItem.allFormats.none { !it.format_note.contains("audio") }
        if (isAudioOnly){
            (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.isClickable = true
            (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.alpha = 0.3f
        }


        val fragmentManager = parentFragmentManager
        val showCommandPage = currentDownloadItem.type == DownloadType.command ||
            !android.util.Patterns.WEB_URL.matcher(currentDownloadItem.url).matches()
        fragmentAdapter = DownloadFragmentAdapter(
            fragmentManager,
            lifecycle,
            null,
            currentDownloadItem,
            isIncognito = incognito,
            showCommand = showCommandPage
        )
        // YTindir: no command page for normal links
        if (!showCommandPage) {
            (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.visibility = View.GONE
        }


        viewPager2.adapter = fragmentAdapter
        viewPager2.isSaveFromParentEnabled = false

        view.post {
            when(currentDownloadItem.type) {
                DownloadType.audio -> {
                    tabLayout.selectTab(tabLayout.getTabAt(0))
                    viewPager2.setCurrentItem(0, false)
                }
                DownloadType.video -> {
                    if (isAudioOnly){
                        tabLayout.getTabAt(0)!!.select()
                        viewPager2.setCurrentItem(0, false)
                        Toast.makeText(context, getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                    }else{
                        tabLayout.getTabAt(1)!!.select()
                        viewPager2.setCurrentItem(1, false)
                    }
                }
                else -> {
                    tabLayout.selectTab(tabLayout.getTabAt(2))
                    viewPager2.postDelayed( {
                        viewPager2.setCurrentItem(2, false)
                    }, 200)
                }
            }
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                if (tab!!.position == 2 && commandTemplateNr == 0){
                    tabLayout.selectTab(tabLayout.getTabAt(1))
                    val s = Snackbar.make(view, getString(R.string.add_template_first), Snackbar.LENGTH_LONG)
                    val snackbarView: View = s.view
                    val snackTextView = snackbarView.findViewById<View>(com.google.android.material.R.id.snackbar_text) as TextView
                    snackTextView.maxLines = 9999999
                    s.setAction(R.string.new_template){
                        UiUtil.showCommandTemplateCreationOrUpdatingSheet(
                            item = null, context = requireActivity(), lifeCycle = this@ConfigureDownloadBottomSheetDialog, commandTemplateViewModel = commandTemplateViewModel,
                            newTemplate = {
                                commandTemplateNr = 1
                                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.isClickable = true
                                (tabLayout.getChildAt(0) as? ViewGroup)?.getChildAt(2)?.alpha = 1f
                                tabLayout.selectTab(tabLayout.getTabAt(2))
                            },
                            dismissed = {}
                        )
                    }
                    s.show()
                }else if (tab.position == 1 && isAudioOnly){
                    tabLayout.selectTab(tabLayout.getTabAt(0))
                    Toast.makeText(context, getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                }else{
                    viewPager2.setCurrentItem(tab.position, false)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {
            }

            override fun onTabReselected(tab: TabLayout.Tab?) {
            }
        })

        viewPager2.registerOnPageChangeCallback(object: ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                tabLayout.selectTab(tabLayout.getTabAt(position))
                runCatching {
                    sharedPreferences.edit(commit = true) {
                        putString("last_used_download_type",
                            listOf(DownloadType.audio, DownloadType.video, DownloadType.command)[position].toString())
                    }
                    fragmentAdapter.updateWhenSwitching(viewPager2.currentItem)
                }
            }
        })

        viewPager2.setPageTransformer(BackgroundToForegroundPageTransformer())

        val ok = view.findViewById<Button>(R.id.bottom_sheet_ok)
        ok!!.setOnClickListener {
            val item = getDownloadItem()
            listener?.onDownloadItemUpdate(item)
            dismiss()
        }

        // YTindir: the title with a pencil (a tap edits the title, author and file name template) and
        // "channel · site 🔗" under it, as on the download card
        val title = view.findViewById<TextView>(R.id.bottom_sheet_title)
        val subtitle = view.findViewById<TextView>(R.id.bottom_sheet_subtitle)
        fun bindHeader(t: String, a: String) {
            GlassCard.bindTitle(title, t.ifBlank { currentDownloadItem.url })
            GlassCard.bindMeta(subtitle, a, currentDownloadItem.url, showLink = true)
            subtitle.isVisible = subtitle.text.isNotBlank()
        }
        bindHeader(currentDownloadItem.title, currentDownloadItem.author)
        title.setOnClickListener {
            val item = runCatching { getDownloadItem() }.getOrNull() ?: return@setOnClickListener
            GlassCard.editTitleDialog(requireActivity(), item) { t, a ->
                fragmentAdapter.fragments.forEach { f -> runCatching { (f as GUISync).updateTitleAuthor(t, a) } }
                bindHeader(t, a)
            }
        }

        // YTindir: the tab's file type next to OK, and incognito in the tabs' option rows
        val formatViewModel = ViewModelProvider(requireActivity())[FormatViewModel::class.java]
        val containerBtn = view.findViewById<MaterialButton>(R.id.bottomsheet_container_button)
        formatViewModel.selectedSizes.value = emptyMap()
        formatViewModel.selectedContainers.value = emptyMap()
        lifecycleScope.launch {
            formatViewModel.selectedContainers.collect {
                GlassCard.bindContainerButton(containerBtn, viewPager2.currentItem, formatViewModel, true)
            }
        }
        viewPager2.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                GlassCard.bindContainerButton(containerBtn, position, formatViewModel, true)
            }
        })
        containerBtn.setOnClickListener {
            val page = fragmentAdapter.fragments.getOrNull(viewPager2.currentItem) as? GlassContainerHost
            page?.showContainerMenu(containerBtn)
        }
        formatViewModel.cardIncognito.value = incognito
        lifecycleScope.launch {
            formatViewModel.cardIncognito.collect {
                incognito = it
                fragmentAdapter.isIncognito = it
            }
        }

    }

    private fun getDownloadItem(selectedTabPosition: Int = tabLayout.selectedTabPosition) : DownloadItem{
        return fragmentAdapter.getDownloadItem(selectedTabPosition)
    }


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
            for (i in 0 until viewPager2.adapter?.itemCount!!){
                if (parentFragmentManager.findFragmentByTag("f${i}") != null){
                    parentFragmentManager.beginTransaction().remove(parentFragmentManager.findFragmentByTag("f$i")!!).commit()
                }
            }
        }
    }

}
