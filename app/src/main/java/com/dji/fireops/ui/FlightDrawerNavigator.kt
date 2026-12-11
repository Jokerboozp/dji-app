package com.dji.fireops.ui

import com.dji.fireops.domain.model.TaskOrder

/**
 * Navigation contract implemented by FlightActivity for drawer & dialog fragments.
 */
interface FlightDrawerNavigator {
    fun openOrderDetail(order: TaskOrder)
    fun openRouteEditorForOrder(orderId: String, routeId: String? = null)
    fun popDrawerToOrderList()
    fun openPilotSelectDialog(orderId: String, routeId: String?, isNewSortie: Boolean)
    fun openPilotPickerForResult(orderId: String)
    fun openCesiumPeakDialog(fireLat: Double, fireLng: Double)
    fun openTargetCalculationDialog(orderId: String)
    fun openManualAlarmDialog(orderId: String)
    fun openEndOrderDialog(orderId: String)
}
