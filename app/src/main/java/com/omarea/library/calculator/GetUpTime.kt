package com.omarea.library.calculator

import java.util.*

// 计算还有多久起床
// getUp = hours * 60 + minutes， 例如 6:30 表示为 6 * 60 + 30 = 390
class GetUpTime(private val getUp: Int) {
    // 现在时间
    val currentTime: Int
        get() {
            val now = Calendar.getInstance()
            return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        }

    // 距离下次起床还有多少分钟
    val minutes: Int
        get() {
            val nowTimeValue = currentTime
            // 距离起床的剩余时间（分钟）
            val timeRemaining = (
                    // 和计算闹钟距离下一次还有多久响的逻辑有点像
                    // 如果已经到/过了今天的起床时间，计算到明天的起床时间还有多久。
                    // 注意这里必须用 >=：nowTimeValue == getUp 时若返回 0，
                    // 调用方（TimingTaskManager.setTask）会得到 delay = 0，
                    // setExactAndAllowWhileIdle 立刻触发 → 重新排程 → 自旋。
                    if (nowTimeValue >= getUp) {
                        // (24 * 60) => 1440
                        // (今天剩余时间 + 明天的起床时间) / 60分钟 计算小时数
                        ((1440 - nowTimeValue) + getUp)
                    }
                    // 如果还没到今天的起床时间
                    else {
                        (getUp - nowTimeValue)
                    })
            return timeRemaining
        }

    val nextGetUpTime: Long
        get() {
            return System.currentTimeMillis() + nextOccurrenceDelayMillis
        }

    /**
     * 距离下一个该时刻的精确毫秒数。
     *
     * 与 minutes 的区别：minutes 以"整分钟"为单位截断，
     * 每次按它重排闹钟都会累积最多 59 秒的漂移；
     * 这里把当前秒数也扣掉，得到精确的目标时间点。
     */
    val nextOccurrenceDelayMillis: Long
        get() {
            val now = Calendar.getInstance()
            val nowMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val deltaMinutes = if (nowMinutes >= getUp) {
                (1440 - nowMinutes) + getUp
            } else {
                getUp - nowMinutes
            }
            val safeDelta = if (deltaMinutes <= 0) 1440 else deltaMinutes
            return safeDelta * 60_000L - now.get(Calendar.SECOND) * 1000L
        }
}