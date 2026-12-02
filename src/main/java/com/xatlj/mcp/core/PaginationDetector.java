package com.xatlj.mcp.core;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * 分页调用识别器。
 *
 * 支持：
 * 1. Controller 直接调用 TableSupport.startPage()
 * 2. Controller 调用 BaseController.startPage()
 * 3. BaseController.startPage() 再调用其他分页包装方法
 *
 * 通过字节码递归分析 startPage() 调用链。
 */
public class PaginationDetector {
    /**
     * 最大递归深度，避免异常调用链无限递归。
     */
    private static final int MAX_DEPTH = 8;
    /**
     * 判断 Controller 方法是否使用若依分页。
     */
    public boolean hasRuoYiStartPage(Method method) {
        String owner = Type.getInternalName(
                method.getDeclaringClass()
        );
        String name = method.getName();
        String descriptor = Type.getMethodDescriptor(method);
        Set<String> visited = new HashSet<String>();
        return analyzeMethod(
                method.getDeclaringClass().getClassLoader(),
                owner,
                name,
                descriptor,
                visited,
                0
        );
    }
    /**
     * 递归分析方法字节码。
     */
    private boolean analyzeMethod(
            ClassLoader classLoader,
            String owner,
            String methodName,
            String methodDescriptor,
            Set<String> visited,
            int depth) {
        if (depth > MAX_DEPTH) {
            return false;
        }
        String key = owner + "#" + methodName + "#" + methodDescriptor;
        // 防止循环调用
        if (!visited.add(key)) {
            return false;
        }
        // 读取目标类字节码
        String resource = owner + ".class";
        try (InputStream input =
                     classLoader.getResourceAsStream(resource)) {
            if (input == null) {
                return false;
            }
            ClassReader reader = new ClassReader(input);
            final boolean[] found = new boolean[]{false};
            final boolean[] methodFound = new boolean[]{false};
            final String[] superName = new String[]{null};
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, String signature, String superClassName, String[] interfaces) {
                    superName[0]=superClassName;
                }
                @Override
                public MethodVisitor visitMethod(
                        int access,
                        String name,
                        String descriptor,
                        String signature,
                        String[] exceptions) {
                    if (!methodName.equals(name)
                            || !methodDescriptor.equals(descriptor)) {
                        return null;
                    }
                    methodFound[0]=true;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(
                                int opcode,
                                String calledOwner,
                                String calledName,
                                String calledDescriptor,
                                boolean isInterface) {
                            if (found[0]) {
                                return;
                            }
                            // 遇到 startPage 包装方法，递归
                            if ("startPage".equals(calledName)) {
                                Type[] argumentTypes =
                                        Type.getArgumentTypes(calledDescriptor);
                                // 有参数的 startPage 不触发自动分页
                                if (argumentTypes.length > 0) {
                                    return;
                                }
                                // 1. 找到若依实际分页入口
                                if (isRuoYiPaginationMethod(
                                        calledOwner,
                                        calledName)) {
                                    found[0] = true;
                                    return;
                                }
                                // 2. 无参startpage
                                boolean result = analyzeMethod(
                                        classLoader,
                                        calledOwner,
                                        calledName,
                                        calledDescriptor,
                                        visited,
                                        depth + 1
                                );
                                if (result) {
                                    found[0] = true;
                                }
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
            if (!found[0] && !methodFound[0] && superName[0] != null) {
                return analyzeMethod(classLoader,superName[0],methodName,methodDescriptor,visited,depth+1);
            }
            return found[0];
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to analyze pagination method: "
                            + owner + "." + methodName
                            + methodDescriptor,
                    e
            );
        }
    }

    /**
     * 判断是否为若依实际分页入口。
     *
     * 不仅识别 TableSupport，也兼容部分若依版本中
     * 通过 PageUtils 包装分页的情况。
     */
    private boolean isRuoYiPaginationMethod(
            String owner,
            String methodName) {
        if (!"startPage".equals(methodName)) {
            return false;
        }
        return owner.endsWith("/TableSupport")
                || owner.endsWith("/PageUtils")
                || owner.endsWith("/PageHelper");
    }
}