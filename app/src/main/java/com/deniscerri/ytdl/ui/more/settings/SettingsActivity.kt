package com.deniscerri.ytdl.ui.more.settings

import com.deniscerri.ytdl.util.ThemeUtil
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.addCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.recyclerview.widget.LinearLayoutManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.SearchSettingsItem
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.databinding.ActivitySettingsBinding
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.ui.more.settings.search.SettingsSearchAdapter
import com.deniscerri.ytdl.util.ApkInstallUtil
import com.google.android.material.appbar.AppBarLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.lazy


class SettingsActivity : BaseActivity(), SettingHost {
    var context: Context? = null
    private lateinit var settingViewModel: SettingsViewModel
    private lateinit var navController: NavController
    private lateinit var searchAdapter: SettingsSearchAdapter

    private lateinit var installLauncher: ActivityResultLauncher<Intent>

    override fun findPref(key: String): Preference? {
        return settingViewModel.settingsFlow.value.first.find { it.preference.key == key }?.preference
    }
    @SuppressLint("NotifyDataSetChanged")
    override fun refreshUI() {
        settingViewModel.indexSearchSettings()
    }
    override fun getHostContext() = this
    override fun getAppInstallLauncher() = installLauncher
    override val activityResultDelegate = PreferenceActivityResultDelegate(this)
    override val hostViewModelStoreOwner by lazy {
        this
    }
    override val hostLifecycleOwner by lazy {
        this
    }
    override val hostView: View? by lazy {
        binding.root
    }
    override fun requestGetParentFragmentManager() = supportFragmentManager
    override fun requestRecreateActivity() = this.recreate()
    override fun requestNavigate(id: Int) {
        closeSearchView()
        navController.navigate(id)
    }

    private val xmlToNavId = mapOf(
        R.xml.general_preferences to R.id.appearanceSettingsFragment,
        R.xml.folders_preference to R.id.folderSettingsFragment,
        R.xml.temporary_files_preferences to R.id.temporaryFilesFragment,
        R.xml.downloading_preferences to R.id.downloadSettingsFragment,
        R.xml.processing_preferences to R.id.processingSettingsFragment,
        R.xml.updating_preferences to R.id.updateSettingsFragment,
        R.xml.ytdlp_update_preferences to R.id.ytdlpUpdateSettingsFragment,
        R.xml.gallery_dl_update_preferences to R.id.galleryDlUpdateSettingsFragment,
        R.xml.app_update_preferences to R.id.appUpdateSettingsFragment,
        R.xml.advanced_preferences to R.id.advancedSettingsFragment,
        R.xml.backup_preferences to R.id.backupSettingsFragment,
        R.xml.about_preferences to R.id.aboutSettingsFragment,
    )
    fun getDestinationIdForXml(xmlRes: Int): Int = xmlToNavId[xmlRes] ?: R.id.mainSettingsFragment

    lateinit var binding: ActivitySettingsBinding
    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        context = baseContext
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        settingViewModel = ViewModelProvider(this)[SettingsViewModel::class.java]
        setContentView(binding.root)

        installLauncher = ApkInstallUtil.registerInstallLauncher(this)

        ViewCompat.setOnApplyWindowInsetsListener(binding.appBar) { v, insets ->
            val topInset = insets.getInsets(
                WindowInsetsCompat.Type.statusBars()
            ).top

            v.setPadding(
                v.paddingLeft,
                topInset,
                v.paddingRight,
                v.paddingBottom
            )

            insets
        }

        val navHostFragment =
            supportFragmentManager.findFragmentById(R.id.frame_layout) as NavHostFragment
        navController = navHostFragment.findNavController()

        val listener =
            NavController.OnDestinationChangedListener { controller, destination, arguments ->
                if (destination.id == R.id.mainSettingsFragment) {
                    if (binding.collapsingToolbar.title != getString(R.string.settings)) {
                        changeTopAppbarTitle(getString(R.string.settings), false)
                        settingViewModel.indexSearchSettings()
                    }
                }
            }

        navController.addOnDestinationChangedListener(listener)
        binding.settingsToolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        onBackPressedDispatcher.addCallback(this) {
            if (binding.searchView.isShowing) {
                binding.searchView.hide()
            } else if (navController.currentDestination?.id == R.id.mainSettingsFragment) {
                navController.popBackStack()
                finishAndRemoveTask()
            } else {
                navController.navigateUp()
            }
        }

        if (savedInstanceState == null) navController.navigate(R.id.mainSettingsFragment)

        //setup search
        val searchBar = binding.searchBar
        ThemeUtil.styleSearchBar(searchBar)
        val searchView = binding.searchView
        searchView.setupWithSearchBar(searchBar)

        searchAdapter = SettingsSearchAdapter(emptyList(), this)
        binding.searchSuggestionsRecycler.layoutManager = LinearLayoutManager(context)
        binding.searchSuggestionsRecycler.adapter = searchAdapter
        binding.searchSuggestionsRecycler.itemAnimator = null

        binding.searchView.editText.addTextChangedListener { text ->
            settingViewModel.setSearchQuery(text.toString())
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingViewModel.settingsFlow.collectLatest { res ->
                    val items = res.first
                    val query = res.second.trim()

                    val filtered = items.filter { item ->
                        val titleMatch = item.preference.title?.toString()?.contains(query, ignoreCase = true) == true
                        val summaryMatch = item.preference.summary?.toString()?.contains(query, ignoreCase = true) == true
                        val groupMatch = item.groupTitle?.contains(query, ignoreCase = true) == true
                        val enTitleMatch = item.englishTitle?.contains(query, ignoreCase = true) == true
                        val enSummaryMatch = item.englishSummary?.contains(query, ignoreCase = true) == true
                        val enGroupMatch = item.englishGroupTitle?.contains(query, ignoreCase = true) == true
                        val keyMatch = item.preference.key?.contains(query, ignoreCase = true) == true
                        (titleMatch || summaryMatch || groupMatch || enTitleMatch || enSummaryMatch || enGroupMatch || keyMatch) && item.preference.isVisible
                    }

                    filtered.forEach { item ->
                        item.module?.bindLogic(item.preference, this@SettingsActivity)
                    }

                    searchAdapter.updateList(filtered)
                    val savedSearch = intent.getStringExtra("search_query")
                    if (!savedSearch.isNullOrBlank()) {
                        binding.searchBar.performClick()
                        intent.removeExtra("search_query")
                        settingViewModel.setSearchQuery(savedSearch)
                    }
                }
            }
        }

        ApkInstallUtil.registerShizukuPermissionListener()
    }

    override fun onDestroy() {
        super.onDestroy()
        ApkInstallUtil.unregisterShizukuPermissionListener()
    }

    override fun onResume() {
        refreshUI()
        super.onResume()
    }

    fun closeSearchView() {
        binding.searchView.hide()
    }

    fun changeTopAppbarTitle(text: String, hideSearch: Boolean = true) {
        if (this::binding.isInitialized) binding.collapsingToolbar.title = text
        binding.searchBar.isVisible = !hideSearch
    }
}