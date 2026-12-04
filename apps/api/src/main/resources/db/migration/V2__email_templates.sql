-- Default e-mail templates (tr / en / az). Editable by administrators afterwards.
-- Register: formal, institutional. Variables: {{name}}, {{institution}}, {{link}}, {{expires}}.

INSERT INTO email_template (id, created_at, updated_at, code, locale, subject, body_html, body_text) VALUES
(gen_random_uuid(), now(), now(), 'identity.invitation', 'tr',
 '{{institution}} Araştırma Bilgi Sistemi hesabınız',
 '<p>Sayın {{name}},</p><p>{{institution}} Araştırma Bilgi Sistemi''nde sizin adınıza bir hesap oluşturulmuştur. Hesabınızı etkinleştirmek ve parolanızı belirlemek için aşağıdaki bağlantıyı kullanınız:</p><p><a href="{{link}}">Hesabımı etkinleştir</a></p><p>Bağlantı {{expires}} tarihine kadar geçerlidir.</p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

{{institution}} Araştırma Bilgi Sistemi''nde sizin adınıza bir hesap oluşturulmuştur. Hesabınızı etkinleştirmek ve parolanızı belirlemek için aşağıdaki bağlantıyı kullanınız:

{{link}}

Bağlantı {{expires}} tarihine kadar geçerlidir.

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.invitation', 'en',
 'Your {{institution}} Research Information System account',
 '<p>Dear {{name}},</p><p>An account has been created for you in the {{institution}} Research Information System. Please use the link below to activate your account and set your password:</p><p><a href="{{link}}">Activate my account</a></p><p>The link is valid until {{expires}}.</p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

An account has been created for you in the {{institution}} Research Information System. Please use the link below to activate your account and set your password:

{{link}}

The link is valid until {{expires}}.

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.invitation', 'az',
 '{{institution}} Tədqiqat İnformasiya Sistemindəki hesabınız',
 '<p>Hörmətli {{name}},</p><p>{{institution}} Tədqiqat İnformasiya Sistemində Sizin adınıza hesab yaradılmışdır. Hesabınızı aktivləşdirmək və şifrənizi təyin etmək üçün aşağıdakı keçiddən istifadə edin:</p><p><a href="{{link}}">Hesabımı aktivləşdir</a></p><p>Keçid {{expires}} tarixinədək etibarlıdır.</p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

{{institution}} Tədqiqat İnformasiya Sistemində Sizin adınıza hesab yaradılmışdır. Hesabınızı aktivləşdirmək və şifrənizi təyin etmək üçün aşağıdakı keçiddən istifadə edin:

{{link}}

Keçid {{expires}} tarixinədək etibarlıdır.

Hörmətlə,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.password_reset', 'tr',
 'Parola sıfırlama talebi',
 '<p>Sayın {{name}},</p><p>Hesabınız için bir parola sıfırlama talebi alınmıştır. Yeni parolanızı belirlemek için aşağıdaki bağlantıyı kullanınız:</p><p><a href="{{link}}">Parolamı sıfırla</a></p><p>Bağlantı {{expires}} tarihine kadar geçerlidir. Bu talebi siz yapmadıysanız bu iletiyi dikkate almayınız; parolanız değişmeyecektir.</p><p>Saygılarımızla,<br>{{institution}}</p>',
 'Sayın {{name}},

Hesabınız için bir parola sıfırlama talebi alınmıştır. Yeni parolanızı belirlemek için aşağıdaki bağlantıyı kullanınız:

{{link}}

Bağlantı {{expires}} tarihine kadar geçerlidir. Bu talebi siz yapmadıysanız bu iletiyi dikkate almayınız; parolanız değişmeyecektir.

Saygılarımızla,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.password_reset', 'en',
 'Password reset request',
 '<p>Dear {{name}},</p><p>We received a request to reset the password for your account. Please use the link below to set a new password:</p><p><a href="{{link}}">Reset my password</a></p><p>The link is valid until {{expires}}. If you did not make this request, please disregard this message; your password will remain unchanged.</p><p>Kind regards,<br>{{institution}}</p>',
 'Dear {{name}},

We received a request to reset the password for your account. Please use the link below to set a new password:

{{link}}

The link is valid until {{expires}}. If you did not make this request, please disregard this message; your password will remain unchanged.

Kind regards,
{{institution}}'),
(gen_random_uuid(), now(), now(), 'identity.password_reset', 'az',
 'Şifrənin bərpası sorğusu',
 '<p>Hörmətli {{name}},</p><p>Hesabınız üçün şifrənin bərpası sorğusu daxil olmuşdur. Yeni şifrə təyin etmək üçün aşağıdakı keçiddən istifadə edin:</p><p><a href="{{link}}">Şifrəmi bərpa et</a></p><p>Keçid {{expires}} tarixinədək etibarlıdır. Bu sorğunu Siz göndərməmisinizsə, bu məktubu nəzərə almayın; şifrəniz dəyişməyəcəkdir.</p><p>Hörmətlə,<br>{{institution}}</p>',
 'Hörmətli {{name}},

Hesabınız üçün şifrənin bərpası sorğusu daxil olmuşdur. Yeni şifrə təyin etmək üçün aşağıdakı keçiddən istifadə edin:

{{link}}

Keçid {{expires}} tarixinədək etibarlıdır. Bu sorğunu Siz göndərməmisinizsə, bu məktubu nəzərə almayın; şifrəniz dəyişməyəcəkdir.

Hörmətlə,
{{institution}}');
