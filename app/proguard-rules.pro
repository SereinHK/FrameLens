# UserService classes are loaded reflectively by Shizuku in a separate process,
# so they must survive any shrinking and keep their names.
-keep class com.framelens.service.** { *; }
-keep class com.framelens.ISamplerService { *; }
-keep class com.framelens.ISamplerService$* { *; }

# Shizuku loads the UserService by its ComponentName-derived class name.
-keepnames class com.framelens.service.SamplerUserService
