package cn.ppps.forwarder.utils

import android.Manifest.permission
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.TextUtils
import androidx.annotation.RequiresPermission
import androidx.core.app.ActivityCompat
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.SimInfo
import com.xuexiang.xutil.XUtil
import com.xuexiang.xutil.resource.ResUtils.getString

@Suppress("DEPRECATION")
class PhoneUtils private constructor() {

    companion object {
        const val TAG = "PhoneUtils"

        /** 获取 sim 卡槽数量，注意不是 sim 卡的数量。*/
        fun getSimSlotCount() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            (App.context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).activeModemCount
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            (App.context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).phoneCount
        else
            -1

        //获取多卡信息
        @SuppressLint("Range")
        fun getSimMultiInfo(): MutableMap<Int, SimInfo> {
            val infoList = HashMap<Int, SimInfo>()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    Log.d(TAG, "1.版本超过5.1，调用系统方法")
                    val mSubscriptionManager = XUtil.getContext().getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                    ActivityCompat.checkSelfPermission(
                        XUtil.getContext(), permission.READ_PHONE_STATE
                    )
                    val activeSubscriptionInfoList: List<SubscriptionInfo>? = mSubscriptionManager.activeSubscriptionInfoList
                    if (!activeSubscriptionInfoList.isNullOrEmpty()) {
                        //1.1.1 有使用的卡，就遍历所有卡
                        for (subscriptionInfo in activeSubscriptionInfoList) {
                            val simInfo = SimInfo()
                            simInfo.mCarrierName = subscriptionInfo.carrierName?.toString()
                            simInfo.mIccId = subscriptionInfo.iccId?.toString()
                            simInfo.mSimSlotIndex = subscriptionInfo.simSlotIndex
                            simInfo.mNumber = subscriptionInfo.number?.toString()
                            simInfo.mCountryIso = subscriptionInfo.countryIso?.toString()
                            simInfo.mSubscriptionId = subscriptionInfo.subscriptionId
                            Log.d(TAG, simInfo.toString())
                            infoList[simInfo.mSimSlotIndex] = simInfo
                        }
                    }
                } else {
                    Log.d(TAG, "2.版本低于5.1的系统，首先调用数据库，看能不能访问到")
                    val uri = Uri.parse("content://telephony/siminfo") //访问raw_contacts表
                    val resolver: ContentResolver = XUtil.getContext().contentResolver
                    val cursor = resolver.query(
                        uri, arrayOf(
                            "_id", "icc_id", "sim_id", "display_name", "carrier_name", "name_source", "color", "number", "display_number_format", "data_roaming", "mcc", "mnc"
                        ), null, null, null
                    )
                    if (cursor != null && cursor.moveToFirst()) {
                        do {
                            val simInfo = SimInfo()
                            simInfo.mCarrierName = cursor.getString(cursor.getColumnIndex("carrier_name"))
                            simInfo.mIccId = cursor.getString(cursor.getColumnIndex("icc_id"))
                            simInfo.mSimSlotIndex = cursor.getInt(cursor.getColumnIndex("sim_id"))
                            simInfo.mNumber = cursor.getString(cursor.getColumnIndex("number"))
                            simInfo.mCountryIso = cursor.getString(cursor.getColumnIndex("mcc"))
                            //val id = cursor.getString(cursor.getColumnIndex("_id"))
                            Log.d(TAG, simInfo.toString())
                            infoList[simInfo.mSimSlotIndex] = simInfo
                        } while (cursor.moveToNext())
                        cursor.close()
                    }
                }
            } catch (e: java.lang.Exception) {
                e.printStackTrace()
                Log.e(TAG, "getSimMultiInfo:", e)
            }
            //仍然获取不到/只获取到一个->取出备注
            /*if (infoList.isEmpty() || infoList.size == 1) {
                Log.d(TAG, "3.直接取出备注框的数据作为信息")
                //为空，两个卡都没有获取到信息
                if (infoList.isEmpty()) {
                    //卡1备注信息不为空
                    val etExtraSim1 = SettingUtils.extraSim1
                    if (!TextUtils.isEmpty(etExtraSim1)) {
                        val simInfo1 = SimInfo()
                        //卡1
                        simInfo1.mSimSlotIndex = 0
                        simInfo1.mNumber = etExtraSim1
                        simInfo1.mSubscriptionId = SettingUtils.subidSim1
                        //把卡放入
                        infoList[simInfo1.mSimSlotIndex] = simInfo1
                    }
                    //卡2备注信息不为空
                    val etExtraSim2 = SettingUtils.extraSim2
                    if (!TextUtils.isEmpty(etExtraSim2)) {
                        val simInfo2 = SimInfo()
                        simInfo2.mSimSlotIndex = 1
                        simInfo2.mNumber = etExtraSim2
                        simInfo2.mSubscriptionId = SettingUtils.subidSim2
                        //把卡放入
                        infoList[simInfo2.mSimSlotIndex] = simInfo2
                    }

                    //有一张卡,判断是卡几
                } else {
                    var infoListIndex = -1
                    for (obj in infoList) {
                        infoListIndex = obj.key
                    }
                    //获取到卡1，且卡2备注信息不为空
                    if (infoListIndex == 0 && !TextUtils.isEmpty(SettingUtils.extraSim2)) {
                        //获取到卡1信息，卡2备注不为空，创建卡2实体
                        val simInfo2 = SimInfo()
                        simInfo2.mSimSlotIndex = 1
                        simInfo2.mNumber = SettingUtils.extraSim2
                        simInfo2.mSubscriptionId = SettingUtils.subidSim1
                        infoList[simInfo2.mSimSlotIndex] = simInfo2
                    } else if (infoListIndex == 1 && !TextUtils.isEmpty(SettingUtils.extraSim1)) {
                        //获取到卡2信息，卡1备注不为空，创建卡1实体
                        val simInfo1 = SimInfo()
                        simInfo1.mSimSlotIndex = 0
                        simInfo1.mNumber = SettingUtils.extraSim1
                        simInfo1.mSubscriptionId = SettingUtils.subidSim1
                        infoList[simInfo1.mSimSlotIndex] = simInfo1
                    }
                }
            }*/
            Log.i(TAG, infoList.toString())
            return infoList
        }

        //获取设备名称
        fun getDeviceName(): String {
            return try {
                Settings.Secure.getString(XUtil.getContentResolver(), "bluetooth_name")
            } catch (e: Exception) {
                e.printStackTrace()
                Log.e(TAG, "getDeviceName:", e)
                Build.BRAND + " " + Build.MODEL
            }
        }

        /**
         * 发送短信
         * <p>需添加权限 {@code <uses-permission android:name="android.permission.SEND_SMS" />}</p>
         *
         * @param subId 发送卡的subId，传入 -1 则 SmsManager.getDefault()
         * @param mobileList 接收号码列表
         * @param message     短信内容
         */
        @Suppress("DEPRECATION")
        @SuppressLint("SoonBlockedPrivateApi", "DiscouragedPrivateApi")
        @RequiresPermission(permission.SEND_SMS)
        fun sendSms(subId: Int, mobileList: String, message: String): String? {
            if (TextUtils.isEmpty(mobileList) || TextUtils.isEmpty(message)) {
                Log.e(TAG, "mobileList or message is empty!")
                return "mobileList or message is empty!"
            }

            val mobiles = mobileList.replace("；", ";").replace("，", ";").replace(",", ";")
            Log.d(TAG, "subId = $subId, mobiles = $mobiles, message = $message")
            val mobileArray = mobiles.split(";".toRegex()).toTypedArray()
            for (mobile in mobileArray) {
                Log.d(TAG, "mobile = $mobile")
                if (!isValidPhoneNumber(mobile)) {
                    Log.e(TAG, "mobile ($mobile) is invalid!")
                    continue
                }

                try {
                    val sendFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_ONE_SHOT
                    val sendPI = PendingIntent.getBroadcast(XUtil.getContext(), 0, Intent(), sendFlags)

                    val smsManager = if (subId > -1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) SmsManager.getSmsManagerForSubscriptionId(
                        subId
                    ) else SmsManager.getDefault()
                    // Android 5.1.1 以下使用反射指定卡槽
                    if (subId > -1 && Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
                        Log.d(TAG, "Android 5.1.1 以下使用反射指定卡槽")
                        val clz = SmsManager::class.java
                        val field = clz.getDeclaredField("mSubId") // 反射拿到变量
                        field.isAccessible = true // 修改权限为可读写
                        field.set(smsManager, subId)
                    }

                    // 切割长短信
                    if (message.length >= 70) {
                        val deliverFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) PendingIntent.FLAG_IMMUTABLE else 0
                        val deliverPI = PendingIntent.getBroadcast(
                            XUtil.getContext(), 0, Intent("DELIVERED_SMS_ACTION"), deliverFlags
                        )

                        val sentPendingIntents = ArrayList<PendingIntent>()
                        val deliveredPendingIntents = ArrayList<PendingIntent>()
                        // Android 16/17 的部分 ROM（ColorOS 17 / MagicOS 等）上，divideMessage() 内部
                        // 会调用 TelephonyManager.getGroupIdLevel1() 并抛异常，导致中文长短信无法发送（issue #773），
                        // 这里降级为本地切分
                        val divideContents = try {
                            smsManager.divideMessage(message)
                        } catch (e: Exception) {
                            Log.e(TAG, "divideMessage() failed: ${e.message}, fallback to local split")
                            splitLongMessage(message)
                        }

                        for (i in divideContents.indices) {
                            sentPendingIntents.add(i, sendPI)
                            deliveredPendingIntents.add(i, deliverPI)
                        }
                        smsManager.sendMultipartTextMessage(
                            mobile, null, divideContents, sentPendingIntents, deliveredPendingIntents
                        )
                    } else {
                        smsManager.sendTextMessage(mobile, null, message, sendPI, null)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "sendSms failed: ${e.message}", e)
                    return e.message.toString()
                }
            }

            return null
        }

        // GSM 03.38 中需转义（占 2 个 septet）或标准表中不存在的字符，出现时无法按 7bit 精确计数
        private const val GSM_7BIT_UNSAFE_CHARS = "^{}\\[\\]|~`"

        /**
         * 本地切分长短信（SmsManager.divideMessage() 不可用时的降级实现）
         *
         * Android 16/17 的部分 ROM（ColorOS 17 / MagicOS 等）在切分「UCS2 编码 + 多段」的长短信时，
         * 框架内部会调用 TelephonyManager.getGroupIdLevel1() 并抛异常，导致长短信发送失败（issue #773）。
         *
         * 单条短信长度为 GSM 7bit 160 / UCS2 70 个字符；拆成多段后每段还需 6 字节 UDH 头，
         * 故多段时分别为 153 / 67 个字符。
         * 为避免计数偏差导致超长，只要出现无法按 GSM 7bit 精确计数的字符，就统一按更短的 UCS2 长度切分。
         */
        private fun splitLongMessage(message: String): ArrayList<String> {
            val result = ArrayList<String>()
            if (message.isEmpty()) return result

            val gsm7Bit = message.none { it > '\u007F' || GSM_7BIT_UNSAFE_CHARS.indexOf(it) >= 0 }
            val singleLimit = if (gsm7Bit) 160 else 70
            val multiLimit = if (gsm7Bit) 153 else 67

            if (message.length <= singleLimit) {
                result.add(message)
                return result
            }

            var start = 0
            while (start < message.length) {
                val end = minOf(start + multiLimit, message.length)
                result.add(message.substring(start, end))
                start = end
            }
            return result
        }

        private fun isValidPhoneNumber(phoneNumber: String): Boolean {
            val regex = Regex("^\\+?\\d{3,20}$")
            return regex.matches(phoneNumber)
        }

    }

    init {
        throw UnsupportedOperationException("u can't instantiate me...")
    }
}
