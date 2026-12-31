/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/ByteString.h>
#include <AK/Function.h>
#include <AK/Optional.h>
#include <LibWebView/PlatformAuthenticatorBackend.h>

namespace Hub {

// The built-in passkey authenticator of a UI that keeps the credentials and verifies the user, where the Hub cannot do
// that itself: on Android, only the app's Java side reaches the Keystore and the system's prompt for the user. The Hub
// holds the credentials while it runs and gives the UI all of them to keep after each change.
class PlatformAuthenticatorInUI final : public WebView::PlatformAuthenticatorBackend {
public:
    AK_ALLOC_WITH_KMALLOC;

    PlatformAuthenticatorInUI();
    virtual ~PlatformAuthenticatorInUI() override;

    static PlatformAuthenticatorInUI* the();

    // The UI tells whether the device can verify its user, and gives the credentials that it keeps, or nothing when
    // it could not read them. Credentials that the Hub has are not replaced, as they can be newer than the UI's.
    static void set_state(bool can_verify_user, Optional<ByteString> credentials_json);
    // The UI also tells whether it can save credentials now, as it only gets a new one once the site has it too.
    void did_verify_user(u64 verification_id, bool is_verified, bool can_save_credentials);

private:
    virtual bool can_verify_user() override;
    virtual u64 verify_user(String const& action, RequestPin, Function<void(bool is_verified)> on_complete) override;
    virtual void cancel_user_verification(u64 user_verification_id) override;
    virtual Optional<Vector<WebView::PublicKeyCredentialSource>> load_credentials() override;
    virtual bool store_credential(WebView::PublicKeyCredentialSource const&) override;
    virtual void update_credential(WebView::PublicKeyCredentialSource const&) override;
    virtual bool remove_credential(ReadonlyBytes credential_id) override;

    void save_credentials();

    u64 m_next_verification_id { 1 };
    u64 m_open_verification_id { 0 };
    bool m_can_save_credentials { false };
    Function<void(bool)> m_on_verified;
};

}
