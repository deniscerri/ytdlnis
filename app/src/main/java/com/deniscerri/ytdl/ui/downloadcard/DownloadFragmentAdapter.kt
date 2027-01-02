package com.deniscerri.ytdl.ui.downloadcard

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.preference.PreferenceManager
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout

/** The download card's pages and tabs: one per download type of the item's engine. */
class DownloadFragmentAdapter (
    fragmentManager : FragmentManager,
    lifecycle : Lifecycle,
    private var result: ResultItem?,
    private var downloadItem: DownloadItem?,
    private val nonSpecific: Boolean = false,
    var isIncognito: Boolean = false
) : FragmentStateAdapter(fragmentManager, lifecycle) {
    var engine = result?.engine ?: downloadItem?.engine ?: Engine.ytdlp
        private set
    val types get() = engine.downloadTypes
    var fragments: List<Fragment> = buildFragments()
        private set

    init {
        fragmentManager.commitNow { fragmentManager.fragments.filter { it is GUISync }.forEach { remove(it) } }
    }

    /** Templates the Command tab can pick from; without any the tab stays dimmed and offers to create one. */
    var commandTemplates = 0
    /** Items without a video stream keep the video tab dimmed. */
    var audioOnly = false
    private var tabLayout: TabLayout? = null
    private var card: View? = null

    private fun buildFragments(): List<Fragment> = types.map { type ->
        when (type) {
            DownloadType.audio -> DownloadAudioFragment(result, downloadItem, "", nonSpecific)
            DownloadType.video -> DownloadVideoFragment(result, downloadItem, "", nonSpecific)
            DownloadType.gallery -> DownloadGalleryFragment(result, downloadItem)
            else -> DownloadCommandFragment(result, downloadItem)
        }
    }

    fun positionOf(type: DownloadType) = types.indexOf(type)

    /** A fetched result can belong to the other engine, whose pages then replace the current ones. */
    @SuppressLint("NotifyDataSetChanged")
    fun setResultItem(res: ResultItem) {
        result = res
        if (res.engine == engine) {
            fragments.forEach { runCatching { (it as GUISync).updateUI(res) } }
            return
        }
        engine = res.engine
        downloadItem = null
        audioOnly = false
        fragments = buildFragments()
        notifyDataSetChanged()
        populateTabs()
    }

    // ids differ per engine, so swapping engines drops the old pages instead of reusing them
    override fun getItemId(position: Int) = itemId(types[position])
    override fun containsItem(itemId: Long) = types.any { itemId(it) == itemId }
    private fun itemId(type: DownloadType) = engine.ordinal * 100L + type.ordinal

    override fun getItemCount() = fragments.size

    override fun createFragment(position: Int) = fragments[position]

    fun getDownloadItem(position: Int): DownloadItem =
        (fragments[position] as GUISync).downloadItem.apply { incognito = isIncognito }

    fun isReady(position: Int) = (fragments[position] as GUISync).isReady

    fun cannotDownloadReason(position: Int): Int? = (fragments[position] as GUISync).cannotDownloadReason()

    /** Title, author and the chosen audio format follow the user between the audio and video tabs. */
    fun updateWhenSwitching(position: Int) {
        val audio = fragments.firstOrNull { it is DownloadAudioFragment } as DownloadAudioFragment? ?: return
        val video = fragments.firstOrNull { it is DownloadVideoFragment } as DownloadVideoFragment? ?: return
        val current = fragments[position]
        val prev = if (current === video) audio.downloadItem else video.downloadItem
        result?.title = prev.title
        result?.author = prev.author
        downloadItem?.title = prev.title
        downloadItem?.author = prev.author
        runCatching {
            (current as GUISync).updateTitleAuthor(prev.title, prev.author)
            when (current) {
                audio -> audio.updateSelectedAudioFormat(video.downloadItem.videoPreferences.audioFormatIDs.first())
                video -> video.updateSelectedAudioFormat(audio.downloadItem.format)
            }
        }
    }

    /** Builds the tabs and keeps them in step with [viewPager2]. [root], the whole card, hosts the snackbars and a gallery's images. */
    fun attach(host: Fragment, root: View, tabLayout: TabLayout, viewPager2: ViewPager2, commandTemplateViewModel: CommandTemplateViewModel) {
        this.tabLayout = tabLayout
        card = root
        viewPager2.adapter = this
        populateTabs()
        val context = host.requireContext()
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                when {
                    types[tab.position] == DownloadType.command && commandTemplates <= 0 -> {
                        select(engine.defaultType)
                        val s = Snackbar.make(root, context.getString(R.string.add_template_first), Snackbar.LENGTH_LONG)
                        s.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).maxLines = Int.MAX_VALUE
                        s.setAction(R.string.new_template) {
                            UiUtil.showCommandTemplateCreationOrUpdatingSheet(
                                item = null, context = host.requireActivity(), lifeCycle = host, commandTemplateViewModel = commandTemplateViewModel,
                                newTemplate = {
                                    commandTemplates = 1
                                    refreshDimming()
                                    select(DownloadType.command)
                                },
                                dismissed = {},
                                defaultEngine = engine
                            )
                        }
                        s.show()
                    }
                    types[tab.position] == DownloadType.video && audioOnly -> {
                        select(DownloadType.audio)
                        Toast.makeText(context, context.getString(R.string.audio_only_item), Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        viewPager2.setCurrentItem(tab.position, false)
                        showGalleryPreview(tab.position)
                    }
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        viewPager2.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                tabLayout.selectTab(tabLayout.getTabAt(position))
                PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
                    putString("last_used_download_type", types[position].toString())
                }
                runCatching { updateWhenSwitching(position) }
            }
        })
    }

    /** A gallery's images are on top of the card only while its tab is open. */
    private fun showGalleryPreview(position: Int) {
        val card = card ?: return
        // the sheet changes height with them
        (card.parent?.parent as? ViewGroup)?.let {
            TransitionManager.beginDelayedTransition(it, AutoTransition().setOrdering(TransitionSet.ORDERING_TOGETHER).setDuration(200)
                .excludeChildren(R.id.download_viewpager, true).excludeChildren(R.id.gallery_preview_images, true))
        }
        card.findViewById<View>(R.id.gallery_preview).visibility = View.GONE
        fragments.forEachIndexed { i, page -> (page as? DownloadGalleryFragment)?.card = card.takeIf { i == position } }
    }

    private fun populateTabs() {
        val tabs = tabLayout ?: return
        tabs.removeAllTabs()
        types.forEach { tabs.addTab(tabs.newTab().setText(it.label), false) }
        refreshDimming()
    }

    fun refreshDimming() {
        dim(positionOf(DownloadType.command), commandTemplates <= 0)
        dim(positionOf(DownloadType.video), audioOnly)
    }

    /** Selects [type]'s tab, or the engine's default when it has no such tab. */
    fun select(type: DownloadType) {
        val position = positionOf(type).takeIf { it >= 0 } ?: positionOf(engine.defaultType)
        tabLayout?.getTabAt(position)?.select()
    }

    fun tabView(position: Int): View? = (tabLayout?.getChildAt(0) as? ViewGroup)?.getChildAt(position)

    private fun dim(position: Int, dimmed: Boolean) {
        if (position >= 0) tabView(position)?.alpha = if (dimmed) 0.3f else 1f
    }
}
