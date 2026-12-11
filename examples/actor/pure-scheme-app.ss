;; 零 Java 纯 Scheme Actor 应用示例
;; 运行方式：
;;   bin/parrot-scheme-actor --entry examples/actor/pure-scheme-app.ss --ask "hello-parrot"
;; 预期输出：
;;   worker:hello-parrot

(import (rnrs)
        (parrot actor))

(define worker #f)

(define (actor-started!)
  ;; 启动后由纯 Scheme 动态创建子 Actor
  (set! worker
    (actor-spawn "worker"
      "(import (rnrs) (parrot actor))
       (define (handle-message msg)
         (message \"bin:parrot.text#v1\"
           (string->utf8
             (string-append \"worker:\" (utf8->string (message-payload msg))))))")))

(define (handle-message msg)
  ;; 将收到的请求转发给子 Worker Actor，并直接返回其应答
  (actor-ask worker msg 3000))
