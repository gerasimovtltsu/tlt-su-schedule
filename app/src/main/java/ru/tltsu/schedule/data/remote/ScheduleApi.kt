package ru.tltsu.schedule.data.remote

import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import ru.tltsu.schedule.util.weekBounds

internal object ScheduleApi {
    private const val ENDPOINT = "https://its.tltsu.ru/api/schedule"

    fun load(teacherId: Int, date: LocalDate): String {
        val profile = ru.tltsu.schedule.domain.model.ScheduleProfile.fromKey(teacherId)
        return loadByType(profile.role.path, profile.id, date)
    }

    fun loadByType(type: String, id: Int, date: LocalDate): String {
        require(id > 0)
        val parameter = when (type) {
            "teacher" -> "teacherId"
            "group" -> "groupId"
            "classroom" -> "classroomId"
            else -> error("Unknown schedule type")
        }
        val (from, to) = weekBounds(date)
        val url = URL("$ENDPOINT/$type?$parameter=$id&fromDate=$from&toDate=$to")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        try {
            check(connection.responseCode == 200) { "HTTP " + connection.responseCode }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
