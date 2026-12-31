# Native Views

- Keep feature logic in Rust. Map declared kinds, properties and tokens to native Views.
- Decode bounded frames off main. Mutate Views only on main. Preserve focus, composition, scroll and stable identity.
- Avoid listener feedback during patches. Detach listeners, dialogs and image requests on removal.
- Verify keyboard, TalkBack labels, contrast, RTL, reduced motion, font scaling, narrow widths and lifecycle.
