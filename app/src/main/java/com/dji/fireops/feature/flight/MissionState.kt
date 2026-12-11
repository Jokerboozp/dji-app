package com.dji.fireops.feature.flight

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.TaskOrder

enum class PrepareStep(val label: String) {
    VALIDATING_ORDER("前置安全规则校验"),
    GENERATING_KMZ("生成 WPMZ KMZ 航线"),
    UPDATING_PILOT("同步执行飞手"),
    UPDATING_ORDER_STATUS("激活工单状态"),
    CREATING_SORTIE("创建飞行架次"),
    UPLOADING_KMZ("上传 KMZ 至无人机"),
    STARTING_WAYLINE("启动机载航线"),
    STARTING_CHANNELS("开启遥测与直播通道")
}

enum class SortieMode(val label: String) {
    WAYLINE("航线自动飞行"),
    MANUAL_RECON("无航线侦查飞行")
}

enum class MissionStage(val label: String) {
    SELECT_ORDER("工单选择与校验"),
    PREPARE_KMZ("航线与 KMZ 生成"),
    API_SYNC("服务端工单同步"),
    KMZ_UPLOAD("KMZ 航线上传"),
    WAYLINE_START("起飞与航线启动"),
    MISSION_ACTIVE("任务执行中"),
    END_ORDER("结单停航清理")
}

enum class FinishReason(val label: String) {
    COMPLETED("航线自然完成"),
    STOPPED_BY_USER("人工停止航线"),
    RETURN_TO_HOME("返航完成")
}

sealed interface WaylineSubState {
    data object NotApplicable : WaylineSubState
    data class Uploading(val progress: Double) : WaylineSubState
    data object Starting : WaylineSubState
    data class Executing(val currentWaypointIndex: Int?) : WaylineSubState
    data object Pausing : WaylineSubState
    data object Paused : WaylineSubState
    data object Resuming : WaylineSubState
    data object Stopping : WaylineSubState
    data class Finished(val reason: FinishReason) : WaylineSubState
}

sealed interface SortieSessionState {
    data object Idle : SortieSessionState
    data class OrderSelected(
        val order: TaskOrder,
        val selectedRouteId: String?
    ) : SortieSessionState

    data class PreparingSortie(
        val order: TaskOrder,
        val step: PrepareStep,
        val progressPercent: Double = 0.0
    ) : SortieSessionState

    data class Active(
        val order: TaskOrder,
        val sortieMode: SortieMode,
        val waylineState: WaylineSubState,
        val manualTakeover: Boolean = false
    ) : SortieSessionState

    data class Ending(val order: TaskOrder) : SortieSessionState
    data class Ended(val orderCode: String, val syncPending: Boolean) : SortieSessionState
    data class Failed(
        val stage: MissionStage,
        val error: AppError,
        val recoverableOrder: TaskOrder?
    ) : SortieSessionState
}
