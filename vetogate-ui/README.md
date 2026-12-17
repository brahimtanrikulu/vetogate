# vetogate-ui — onay ekranı

Angular 22 (standalone, zoneless, signals). Derlenen dosyalar gateway jar'ına gömülür ve
`http://<gateway>/approvals/` altında sunulur. Ayrı bir web sunucusu gerekmez.

## Maven ile (önerilen)

Kök klasörde `./mvnw install` bu modülü de derler. `frontend-maven-plugin`, Node'u
`target/node` içine kurar. Ardından sırasıyla `npm ci`, `npm run build` ve `npm run test:ci`
çalışır. `-DskipTests` verilirse arayüz testleri de atlanır.

## Node ile hızlı geliştirme

```bash
npm ci
npm run build      # çıktı: target/ui (Maven bunu META-INF/resources/approvals'a koyar)
npm run test:ci    # Vitest, tek sefer
```

Ekran yalnız aynı origin'deki `/api/...` uçlarını çağırır. Çalışan bir gateway olmadan
yalnız testler anlamlıdır.

## Güvenlik notları

- Ajan parametreleri saldırgan kontrolünde sayılır. Yalnız metin olarak gösterilirler;
  `innerHTML` ve `bypassSecurityTrust*` kullanılmaz.
- Görünmez ve yön değiştiren karakterler görünür yazılır (`src/app/shared/reveal-invisible.ts`).
- Token `sessionStorage`'da durur ve yalnız aynı origin'deki `/api/` isteklerine eklenir.
- CSP başlıklarını gateway koyar (`SecurityConfig.uiSecurity`). Production build'de
  `inlineCritical` kapalıdır, çünkü ürettiği satır içi `onload` kodu `script-src 'self'` ile çalışmaz.
