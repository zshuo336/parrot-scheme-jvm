;; Scheme Actor 调用 Java 写的 Actor 示例
;; 宿主启动时需通过 SchemeActorLauncher.Builder#javaActor("java-discount", ...) 注册 Java Actor。
;; 完整宿主装配与双向闭环见同目录 JavaSchemeBidirectionalDemo.java。

(import (rnrs)
        (parrot actor))

(define (handle-message msg)
  (let* ((discount (actor-lookup "/user/java-discount"))
         (res      (actor-ask discount msg 3000)))
    (message "bin:parrot.text#v1"
      (string->utf8
        (string-append "scheme[" (utf8->string (message-payload res)) "]")))))
