package cn.ppps.forwarder.fragment.client

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import android.view.LayoutInflater
import android.view.ViewGroup
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.databinding.FragmentClientCloneBinding
import cn.ppps.forwarder.entity.CloneInfo
import cn.ppps.forwarder.utils.ConfigBackup
import cn.ppps.forwarder.utils.XToastUtils
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xui.widget.dialog.materialdialog.MaterialDialog
import java.util.Date

@Suppress("PrivatePropertyName")
@Page(name = "一键换新机")
class CloneFragment : BaseFragment<FragmentClientCloneBinding?>() {


    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentClientCloneBinding {
        return FragmentClientCloneBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        val titleBar = super.initTitle()!!.setImmersive(false)
        titleBar.setTitle(R.string.sms_backup_title)
        return titleBar
    }

    override fun initViews() = Unit

    override fun initListeners() {
        binding!!.btnExport.setOnClickListener { exportLauncher.launch("SmsForwarder.json") }
        binding!!.btnImport.setOnClickListener { importLauncher.launch(arrayOf("application/json", "text/plain")) }
    }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            try {
                val json = Gson().toJson(ConfigBackup.exportSettings())
                requireContext().contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(json) }
                    ?: error(getString(R.string.export_failed))
                XToastUtils.success(getString(R.string.export_succeeded))
            } catch (e: Exception) {
                XToastUtils.error(String.format(getString(R.string.export_failed_tips), e.message))
            }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            MaterialDialog.Builder(requireContext())
                .title(R.string.clone)
                .content(R.string.import_sms_backup_confirm)
                .positiveText(R.string.lab_yes)
                .negativeText(R.string.lab_no)
                .onPositive { _, _ -> importBackup(uri) }
                .show()
        }
    }

    private fun importBackup(uri: Uri) {
        try {
            val gson = GsonBuilder()
                .registerTypeAdapter(Date::class.java, JsonDeserializer<Any?> { _, _, _ -> Date() })
                .create()
            val backup = requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                gson.fromJson(it, CloneInfo::class.java)
            } ?: error(getString(R.string.import_failed))
            ConfigBackup.restoreSettings(backup)
            XToastUtils.success(getString(R.string.import_succeeded))
        } catch (e: Exception) {
            XToastUtils.error(String.format(getString(R.string.import_failed_tips), e.message))
        }
    }

}