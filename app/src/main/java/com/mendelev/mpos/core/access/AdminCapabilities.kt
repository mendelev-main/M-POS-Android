package com.mendelev.mpos.core.access

enum class AdminAccess { FULL, TEMPORARY }
enum class AdminCapability { GENERAL, NETWORK, MANAGEMENT, ANALYTICS, PRODUCT_VALUES, BACKUP }

@Suppress("UNUSED_PARAMETER")
fun AdminState.permits(capability: AdminCapability): Boolean = active
