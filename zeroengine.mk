#
# SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
# SPDX-License-Identifier: Apache-2.0
#

PRODUCT_PACKAGES += \
    ZeroEngine

# zeroengined: ZeroEngine's kernel writes and game skin loop in a process of their own. ZeroEngine
# only does them in its own process while zeroengined is down.
PRODUCT_PACKAGES += \
    zeroengined

# Frame generation (native/zeroframe), off unless the device asks for it before this is inherited:
#   IS_DEVICE_SUPPORT_ZEROFRAME := true
# It takes a GPU with room to spare. Without the switch the library is not in the
# image and ZeroEngine shows nothing of it.
ifeq ($(IS_DEVICE_SUPPORT_ZEROFRAME),true)
PRODUCT_PACKAGES += \
    libzeroframe
endif
