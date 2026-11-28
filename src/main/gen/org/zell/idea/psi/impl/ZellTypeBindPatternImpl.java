// This is a generated file. Not intended for manual editing.
package org.zell.idea.psi.impl;

import java.util.List;
import org.jetbrains.annotations.*;
import com.intellij.lang.ASTNode;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.util.PsiTreeUtil;
import static org.zell.idea.psi.ZellTypes.*;
import com.intellij.extapi.psi.ASTWrapperPsiElement;
import org.zell.idea.psi.*;

public class ZellTypeBindPatternImpl extends ASTWrapperPsiElement implements ZellTypeBindPattern {

  public ZellTypeBindPatternImpl(@NotNull ASTNode node) {
    super(node);
  }

  public void accept(@NotNull ZellVisitor visitor) {
    visitor.visitTypeBindPattern(this);
  }

  @Override
  public void accept(@NotNull PsiElementVisitor visitor) {
    if (visitor instanceof ZellVisitor) accept((ZellVisitor)visitor);
    else super.accept(visitor);
  }

  @Override
  @NotNull
  public ZellType getType() {
    return notNullChild(PsiTreeUtil.getChildOfType(this, ZellType.class));
  }

  @Override
  @NotNull
  public ZellVarName getVarName() {
    return notNullChild(PsiTreeUtil.getChildOfType(this, ZellVarName.class));
  }

}
