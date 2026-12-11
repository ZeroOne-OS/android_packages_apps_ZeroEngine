#
# SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
# SPDX-License-Identifier: Apache-2.0
#
# Include from the device's BoardConfig.mk, after BOARD_USES_QCOM_HARDWARE is set.

BOARD_VENDOR_SEPOLICY_DIRS += packages/apps/ZeroEngine/sepolicy/common
ifeq ($(BOARD_USES_QCOM_HARDWARE),true)
BOARD_VENDOR_SEPOLICY_DIRS += packages/apps/ZeroEngine/sepolicy/qcom
endif
